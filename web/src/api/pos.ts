import type { MessageInitShape } from '@bufbuild/protobuf'
import type { IsoDate } from '@/lib/dates'
import { del, get, message, post, put } from './request'
import {
  AddLinesRequestSchema,
  ListOpenSessionsResponseSchema,
  TableSessionSchema,
  UpdateLineRequestSchema,
  VoidLineRequestSchema,
  type NewLineSchema,
} from '@/api/gen/reservario/ordering/v1/order_service_pb.js'
import {
  ApplyDiscountRequestSchema,
  BillSchema,
  BillingSettingsSchema,
  GetBillsResponseSchema,
  ListReceiptsResponseSchema,
  ReceiptSchema,
  RefundPaymentRequestSchema,
  SplitBillRequestSchema,
  TakePaymentRequestSchema,
  TakingsSchema,
  UpdateBillingSettingsRequestSchema,
} from '@/api/gen/reservario/ordering/v1/billing_service_pb.js'

const session = (id: string, sessionId: string) => `/restaurants/${id}/sessions/${sessionId}`

export const pos = {
  openSessions: (id: string) => get(ListOpenSessionsResponseSchema, `/restaurants/${id}/sessions`),
  session: (id: string, sessionId: string) => get(TableSessionSchema, session(id, sessionId)),
  askForBill: (id: string, sessionId: string, requested: boolean) =>
    post(TableSessionSchema, `${session(id, sessionId)}/bill-request`, undefined, { params: { requested } }),
  close: (id: string, sessionId: string) => post(TableSessionSchema, `${session(id, sessionId)}/close`),

  addLines: (id: string, sessionId: string, lines: MessageInitShape<typeof NewLineSchema>[], key: string) =>
    post(TableSessionSchema, `${session(id, sessionId)}/lines`, message(AddLinesRequestSchema, { lines }), { key }),
  updateLine: (id: string, sessionId: string, lineId: string, body: { quantity: string; note: string }) =>
    put(TableSessionSchema, `${session(id, sessionId)}/lines/${lineId}`, message(UpdateLineRequestSchema, body)),
  voidLine: (id: string, sessionId: string, lineId: string, reason: string) =>
    del(TableSessionSchema, `${session(id, sessionId)}/lines/${lineId}`, message(VoidLineRequestSchema, { reason })),
  fireCourse: (id: string, sessionId: string, courseNo: number) =>
    post(TableSessionSchema, `${session(id, sessionId)}/courses/${courseNo}/fire`),
  serveLine: (id: string, sessionId: string, lineId: string) =>
    post(TableSessionSchema, `${session(id, sessionId)}/lines/${lineId}/serve`),

  bills: (id: string, sessionId: string) => get(GetBillsResponseSchema, `${session(id, sessionId)}/bills`),
  split: (id: string, sessionId: string, body: MessageInitShape<typeof SplitBillRequestSchema>) =>
    post(GetBillsResponseSchema, `${session(id, sessionId)}/bills/split`, message(SplitBillRequestSchema, body)),
  discount: (id: string, sessionId: string, billId: string, body: MessageInitShape<typeof ApplyDiscountRequestSchema>) =>
    post(BillSchema, `${session(id, sessionId)}/bills/${billId}/discount`, message(ApplyDiscountRequestSchema, body)),
  removeDiscount: (id: string, sessionId: string, discountId: string) =>
    del(GetBillsResponseSchema, `${session(id, sessionId)}/discounts/${discountId}`),

  pay: (id: string, billId: string, body: MessageInitShape<typeof TakePaymentRequestSchema>, key: string) =>
    post(BillSchema, `/restaurants/${id}/bills/${billId}/payments`, message(TakePaymentRequestSchema, body), { key }),
  refund: (id: string, paymentId: string, body: MessageInitShape<typeof RefundPaymentRequestSchema>, key: string) =>
    post(BillSchema, `/restaurants/${id}/payments/${paymentId}/refund`, message(RefundPaymentRequestSchema, body), { key }),

  issueReceipt: (id: string, billId: string, key: string) =>
    post(ReceiptSchema, `/restaurants/${id}/bills/${billId}/receipt`, undefined, { key }),
  receipt: (id: string, billId: string) => get(ReceiptSchema, `/restaurants/${id}/bills/${billId}/receipt`),
  reprint: (id: string, billId: string) => post(ReceiptSchema, `/restaurants/${id}/bills/${billId}/receipt/reprint`),
  receiptsOf: (id: string, date: IsoDate) => get(ListReceiptsResponseSchema, `/restaurants/${id}/receipts`, { date }),

  settings: (id: string) => get(BillingSettingsSchema, `/restaurants/${id}/billing-settings`),
  saveSettings: (id: string, serviceChargePercent: string) =>
    put(
      BillingSettingsSchema,
      `/restaurants/${id}/billing-settings`,
      message(UpdateBillingSettingsRequestSchema, { serviceChargePercent }),
    ),
  takings: (id: string, from: IsoDate, to: IsoDate) => get(TakingsSchema, `/restaurants/${id}/takings`, { from, to }),
}
