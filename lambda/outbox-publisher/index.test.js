/**
 * Unit tests for the Outbox Publisher Lambda handler.
 *
 * We mock @aws-sdk/client-sns so no real AWS calls are made.
 * The DynamoDB unmarshalling is tested with real data to catch
 * any format mismatches early.
 */

"use strict";

const { SNSClient, PublishCommand } = require("@aws-sdk/client-sns");

// Mock the entire SNS SDK module before requiring the handler.
jest.mock("@aws-sdk/client-sns", () => {
  const mockSend = jest.fn();
  return {
    SNSClient: jest.fn(() => ({ send: mockSend })),
    PublishCommand: jest.fn(),
  };
});

// Set the required env var before loading the handler.
process.env.SNS_TOPIC_ARN = "arn:aws:sns:eu-west-2:123456789012:order-service-dev-orders-topic";

const { handler } = require("./index");

// Helper: build a DynamoDB Stream INSERT record from a plain object.
function makeInsertRecord(item, sequenceNumber = "100") {
  // Convert plain JS object to DynamoDB JSON format.
  const dynamoImage = {};
  for (const [key, value] of Object.entries(item)) {
    if (value !== null && value !== undefined) {
      dynamoImage[key] = { S: String(value) };
    }
  }
  return {
    eventName: "INSERT",
    dynamodb: {
      SequenceNumber: sequenceNumber,
      NewImage: dynamoImage,
    },
  };
}

describe("Outbox Publisher Lambda", () => {
  let mockSend;

  beforeEach(() => {
    jest.clearAllMocks();
    // Access the mock send function from the mocked SNSClient instance.
    mockSend = new SNSClient({}).send;
    mockSend.mockResolvedValue({ MessageId: "test-message-id-123" });
  });

  // ── Happy path ──────────────────────────────────────────────────────────────

  test("publishes INSERT record to SNS with correct attributes", async () => {
    const record = makeInsertRecord({
      eventId:     "evt-uuid-1",
      aggregateId: "order-uuid-1",
      eventType:   "ORDER_CREATED",
      payload:     JSON.stringify({ orderId: "order-uuid-1", status: "PENDING" }),
      traceparent: "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
      tracestate:  "rayan=value",
      createdAt:   "2026-04-14T10:00:00Z",
      ttl:         "1744884000",
    });

    const result = await handler({ Records: [record] });

    expect(result.batchItemFailures).toHaveLength(0);
    expect(mockSend).toHaveBeenCalledTimes(1);

    // Inspect the PublishCommand that was constructed.
    const publishArgs = PublishCommand.mock.calls[0][0];
    expect(publishArgs.TopicArn).toBe(process.env.SNS_TOPIC_ARN);
    expect(publishArgs.Subject).toBe("ORDER_CREATED");
    expect(JSON.parse(publishArgs.Message)).toEqual({ orderId: "order-uuid-1", status: "PENDING" });

    // Verify all message attributes are present.
    expect(publishArgs.MessageAttributes.eventType.StringValue).toBe("ORDER_CREATED");
    expect(publishArgs.MessageAttributes["X-Correlation-Id"].StringValue).toBe("order-uuid-1");
    expect(publishArgs.MessageAttributes.traceparent.StringValue).toBe(
      "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
    );
    expect(publishArgs.MessageAttributes.tracestate.StringValue).toBe("rayan=value");
  });

  test("publishes without tracestate when not present in outbox record", async () => {
    const record = makeInsertRecord({
      eventId:     "evt-uuid-2",
      aggregateId: "order-uuid-2",
      eventType:   "ORDER_CREATED",
      payload:     JSON.stringify({ orderId: "order-uuid-2" }),
      traceparent: "00-trace-parent-value-01",
      createdAt:   "2026-04-14T10:00:00Z",
    });

    await handler({ Records: [record] });

    const publishArgs = PublishCommand.mock.calls[0][0];
    expect(publishArgs.MessageAttributes.traceparent).toBeDefined();
    expect(publishArgs.MessageAttributes.tracestate).toBeUndefined();
  });

  test("publishes without trace headers when neither traceparent nor tracestate are present", async () => {
    const record = makeInsertRecord({
      eventId:     "evt-uuid-3",
      aggregateId: "order-uuid-3",
      eventType:   "ORDER_CREATED",
      payload:     JSON.stringify({ orderId: "order-uuid-3" }),
      createdAt:   "2026-04-14T10:00:00Z",
    });

    await handler({ Records: [record] });

    const publishArgs = PublishCommand.mock.calls[0][0];
    expect(publishArgs.MessageAttributes.traceparent).toBeUndefined();
    expect(publishArgs.MessageAttributes.tracestate).toBeUndefined();
  });

  // ── Non-INSERT events ───────────────────────────────────────────────────────

  test("skips MODIFY records without publishing", async () => {
    const record = { eventName: "MODIFY", dynamodb: { SequenceNumber: "200", NewImage: {} } };

    const result = await handler({ Records: [record] });

    expect(result.batchItemFailures).toHaveLength(0);
    expect(mockSend).not.toHaveBeenCalled();
  });

  test("skips REMOVE records without publishing", async () => {
    const record = { eventName: "REMOVE", dynamodb: { SequenceNumber: "300", OldImage: {} } };

    const result = await handler({ Records: [record] });

    expect(result.batchItemFailures).toHaveLength(0);
    expect(mockSend).not.toHaveBeenCalled();
  });

  // ── Partial batch failure handling ──────────────────────────────────────────

  test("returns batchItemFailures for a record that fails SNS publish", async () => {
    mockSend.mockRejectedValueOnce(new Error("SNS unavailable"));

    const record = makeInsertRecord({
      eventId:     "evt-fail-1",
      aggregateId: "order-fail-1",
      eventType:   "ORDER_CREATED",
      payload:     JSON.stringify({ orderId: "order-fail-1" }),
    }, "seq-fail-1");

    const result = await handler({ Records: [record] });

    expect(result.batchItemFailures).toHaveLength(1);
    expect(result.batchItemFailures[0].itemIdentifier).toBe("seq-fail-1");
  });

  test("processes successful records even when one record fails", async () => {
    // First record fails, second succeeds.
    mockSend
      .mockRejectedValueOnce(new Error("Transient SNS error"))
      .mockResolvedValueOnce({ MessageId: "ok-message-id" });

    const failRecord = makeInsertRecord({
      eventId: "evt-fail", aggregateId: "order-fail",
      eventType: "ORDER_CREATED", payload: "{}",
    }, "seq-fail");

    const okRecord = makeInsertRecord({
      eventId: "evt-ok", aggregateId: "order-ok",
      eventType: "ORDER_CREATED", payload: JSON.stringify({ orderId: "order-ok" }),
    }, "seq-ok");

    const result = await handler({ Records: [failRecord, okRecord] });

    // Only the failed record is returned for retry.
    expect(result.batchItemFailures).toHaveLength(1);
    expect(result.batchItemFailures[0].itemIdentifier).toBe("seq-fail");
    // SNS was called twice — once for each INSERT.
    expect(mockSend).toHaveBeenCalledTimes(2);
  });

  // ── Missing payload guard ───────────────────────────────────────────────────

  test("returns batchItemFailure for a record with no payload", async () => {
    const record = makeInsertRecord({
      eventId:     "evt-no-payload",
      aggregateId: "order-no-payload",
      eventType:   "ORDER_CREATED",
      // payload intentionally omitted
    }, "seq-no-payload");

    const result = await handler({ Records: [record] });

    expect(result.batchItemFailures).toHaveLength(1);
    expect(mockSend).not.toHaveBeenCalled();
  });
});
