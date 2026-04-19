/**
 * Outbox Publisher Lambda
 *
 * Triggered by DynamoDB Streams on the outbox-events table.
 *
 * ─── What it does ───────────────────────────────────────────────────────────
 *
 *  For every INSERT event in the stream:
 *    1. Unmarshal the DynamoDB record into a plain JS object.
 *    2. Extract the pre-serialised JSON payload, trace headers, and metadata.
 *    3. Publish to SNS with the original W3C traceparent/tracestate headers
 *       injected as message attributes — continuing the distributed trace that
 *       was started by the HTTP request in the Spring Boot service.
 *    4. Return batchItemFailures for any records that fail, so Lambda retries
 *       only the failed items (not the entire batch).
 *
 * ─── Why Node.js? ───────────────────────────────────────────────────────────
 *
 *  No deserialisation of Java-specific types, no cold-start JVM overhead.
 *  The payload is already a JSON string stored verbatim in DynamoDB — this
 *  Lambda simply forwards it to SNS without any schema translation.
 *
 * ─── Environment variables ──────────────────────────────────────────────────
 *
 *  SNS_TOPIC_ARN   ARN of the orders SNS topic (set by Terraform)
 *
 * ─── DynamoDB Stream event format ───────────────────────────────────────────
 *
 *  Each record in event.Records has:
 *    - eventName: "INSERT" | "MODIFY" | "REMOVE"
 *    - dynamodb.NewImage: the full DynamoDB item in DynamoDB JSON format
 *
 *  OutboxEvent fields we use:
 *    - eventId     (S)  → SNS MessageDeduplicationId (FIFO) or correlation ID
 *    - aggregateId (S)  → orderId, used as X-Correlation-Id message attribute
 *    - eventType   (S)  → SNS Subject + eventType message attribute
 *    - payload     (S)  → SNS Message body (raw JSON OrderEvent)
 *    - traceparent (S)  → W3C trace header for distributed tracing
 *    - tracestate  (S)  → W3C trace header (optional)
 */

"use strict";

const { SNSClient, PublishCommand } = require("@aws-sdk/client-sns");
const { unmarshall } = require("@aws-sdk/util-dynamodb");

// Re-use the SNS client across warm Lambda invocations to avoid re-initialising
// the SDK on every call (saves ~50ms per invocation).
const snsClient = new SNSClient({});

const TOPIC_ARN = process.env.SNS_TOPIC_ARN;

/**
 * Lambda handler — processes a batch of DynamoDB Stream records.
 *
 * Uses partial batch failure reporting: if some records succeed and others
 * fail, only the failed record IDs are returned in batchItemFailures.
 * Lambda will re-deliver only those records on the next attempt.
 *
 * @param {import("aws-lambda").DynamoDBStreamEvent} event
 * @returns {{ batchItemFailures: Array<{ itemIdentifier: string }> }}
 */
exports.handler = async (event) => {
  console.log(`Processing batch of ${event.Records.length} stream record(s)`);

  const batchItemFailures = [];

  for (const record of event.Records) {
    const sequenceNumber = record.dynamodb?.SequenceNumber;

    try {
      // We only act on INSERT events.
      // MODIFY and REMOVE are ignored — we never update outbox records from
      // the app, and REMOVE is handled by DynamoDB TTL (no action needed).
      if (record.eventName !== "INSERT") {
        console.log(`Skipping ${record.eventName} record (sequenceNumber=${sequenceNumber})`);
        continue;
      }

      if (!record.dynamodb?.NewImage) {
        console.warn(`INSERT record missing NewImage (sequenceNumber=${sequenceNumber}), skipping`);
        continue;
      }

      // Convert DynamoDB JSON ({"S": "value"}) to a plain JS object.
      const outboxEvent = unmarshall(record.dynamodb.NewImage);

      console.log(
        `Publishing outbox event: eventId=${outboxEvent.eventId}` +
          ` eventType=${outboxEvent.eventType}` +
          ` aggregateId=${outboxEvent.aggregateId}`
      );

      await publishToSns(outboxEvent);

      console.log(
        `Successfully published eventId=${outboxEvent.eventId} to SNS`
      );
    } catch (err) {
      // Log the error but do NOT re-throw — we use partial batch failure
      // reporting instead. Re-throwing would fail the entire batch.
      console.error(
        `Failed to process record sequenceNumber=${sequenceNumber}: ${err.message}`,
        err
      );
      batchItemFailures.push({ itemIdentifier: sequenceNumber });
    }
  }

  if (batchItemFailures.length > 0) {
    console.warn(
      `Batch complete with ${batchItemFailures.length} failure(s) — Lambda will retry failed records`
    );
  }

  // Returning batchItemFailures enables "ReportBatchItemFailures" on the
  // event source mapping. Failed records are re-queued; successful ones are
  // not retried. This prevents a single bad message from blocking the shard.
  return { batchItemFailures };
};

// ─── Private helpers ─────────────────────────────────────────────────────────

/**
 * Publishes a single outbox event to the SNS topic.
 *
 * Message attributes carry:
 *   - eventType       → lets subscribers filter by event type
 *   - X-Correlation-Id → orderId for log correlation across services
 *   - traceparent     → W3C trace header (re-injected from the stored value)
 *   - tracestate      → W3C trace header (optional, only if present)
 *
 * @param {object} outboxEvent  unmarshalled OutboxEvent from DynamoDB
 */
async function publishToSns(outboxEvent) {
  if (!TOPIC_ARN) {
    throw new Error("SNS_TOPIC_ARN environment variable is not set");
  }

  // The payload is the pre-serialised OrderEvent JSON string stored by
  // OutboxEventRepository. We forward it verbatim — no re-serialisation needed.
  if (!outboxEvent.payload) {
    throw new Error(`OutboxEvent ${outboxEvent.eventId} has no payload`);
  }

  // Build SNS message attributes.
  // All attributes use dataType "String" so downstream SQS consumers can read
  // them directly from MessageAttributes without any special parsing.
  const messageAttributes = {
    eventType: {
      DataType: "String",
      StringValue: outboxEvent.eventType || "UNKNOWN",
    },
    "X-Correlation-Id": {
      DataType: "String",
      StringValue: outboxEvent.aggregateId || outboxEvent.eventId,
    },
  };

  // Re-inject the W3C trace headers stored in the outbox record.
  // This continues the distributed trace that was started on the HTTP thread
  // in the Spring Boot service — the SQS consumer can extract these and
  // create a CONSUMER span as a child of the original SERVER span.
  if (outboxEvent.traceparent) {
    messageAttributes["traceparent"] = {
      DataType: "String",
      StringValue: outboxEvent.traceparent,
    };
  }
  if (outboxEvent.tracestate) {
    messageAttributes["tracestate"] = {
      DataType: "String",
      StringValue: outboxEvent.tracestate,
    };
  }

  const command = new PublishCommand({
    TopicArn: TOPIC_ARN,
    Message: outboxEvent.payload,
    Subject: outboxEvent.eventType,
    MessageAttributes: messageAttributes,
  });

  const response = await snsClient.send(command);
  console.log(
    `SNS publish succeeded: messageId=${response.MessageId}` +
      ` eventId=${outboxEvent.eventId}`
  );
}
