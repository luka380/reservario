import type { Bill, Payment } from '@/api/gen/reservario/ordering/v1/billing_service_pb.js'
import { minorOf } from '@/lib/format'

/** What is still owed on a bill, in minor units. A settled one owes nothing, whatever was given back. */
export const outstandingOf = (bill: Bill): number =>
  bill.status === 'OPEN' ? Math.max(0, minorOf(bill.total) - minorOf(bill.paid)) : 0

/** What has not been given back of a payment. */
export const keptOf = (payment: Payment): number => minorOf(payment.amount) - minorOf(payment.refunded)

/** The notes people pay with. A currency that is not here has notes of 5, 10, 20, 50 and 100. */
const NOTES: Record<string, number[]> = {
  RSD: [100, 500, 1000, 2000, 5000],
  MKD: [100, 200, 500, 1000, 2000],
  HUF: [1000, 2000, 5000, 10000, 20000],
}

/** Suggested sums for a cash payment: what people hand over when they do not have the exact amount. */
export function roundSums(amount: number, currency: string): number[] {
  const steps = (NOTES[currency] ?? [5, 10, 20, 50, 100]).map((note) => note * 100)
  const sums = steps.map((step) => Math.ceil(amount / step) * step).filter((sum) => sum > amount)
  return [...new Set(sums)].slice(0, 3)
}
