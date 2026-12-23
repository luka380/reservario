import type { Bill, Payment } from '@/api/gen/reservario/ordering/v1/billing_service_pb.js'
import { minorOf } from '@/lib/format'

/** What is still owed on a bill, in minor units. A settled one owes nothing, whatever was given back. */
export const outstandingOf = (bill: Bill): number =>
  bill.status === 'OPEN' ? Math.max(0, minorOf(bill.total) - minorOf(bill.paid)) : 0

/** What has not been given back of a payment. */
export const keptOf = (payment: Payment): number => minorOf(payment.amount) - minorOf(payment.refunded)

/** Suggested notes for a cash payment: the exact amount, then the round sums people hand over. */
export function roundSums(amount: number): number[] {
  const steps = [100, 500, 1000, 2000, 5000].map((note) => note * 100)
  const sums = steps.map((step) => Math.ceil(amount / step) * step).filter((sum) => sum > amount)
  return [...new Set(sums)].slice(0, 3)
}
