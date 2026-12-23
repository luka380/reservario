import type { Bill } from '@/api/gen/reservario/ordering/v1/billing_service_pb.js'

/** What is still owed on a bill, in minor units. */
export function outstandingOf(bill: Bill): number {
  return Number(bill.total?.amountMinor ?? 0n) - Number(bill.paid?.amountMinor ?? 0n)
}
