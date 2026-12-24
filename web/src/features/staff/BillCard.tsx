import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useActionKey } from '@/api/idempotency'
import { pos } from '@/api/pos'
import { uuid } from '@/api/request'
import { Badge, Button, ErrorNotice, Field, Sheet } from '@/components/ui'
import { instantOf } from '@/lib/dates'
import { amountText, formatMoney, formatQuantity, formatTime, minorOf, money, parseAmount, parseDecimal } from '@/lib/format'
import { useAction, useHere } from '@/routes/here'
import type { Bill, BillDiscount, Payment } from '@/api/gen/reservario/ordering/v1/billing_service_pb.js'
import type { TableSession } from '@/api/gen/reservario/ordering/v1/order_service_pb.js'
import { keptOf, outstandingOf } from './billMath'
import { PaySheet } from './PaySheet'
import { ReceiptSheet } from './ReceiptSheet'
import { TILL } from './stale'

type Asking = 'pay' | 'discount' | 'receipt' | null

export function BillCard({ bill, session }: { bill: Bill; session: TableSession }) {
  const { t } = useTranslation()
  const { id, can } = useHere()
  const sessionId = session.id!.value
  const billId = bill.id!.value
  const [asking, setAsking] = useState<Asking>(null)
  const [refunding, setRefunding] = useState<Payment | null>(null)
  const once = useActionKey()
  const issue = useAction(() => once((key) => pos.issueReceipt(id, billId, key)), { stale: TILL, onDone: () => setAsking('receipt') })
  const removeDiscount = useAction((discountId: string) => pos.removeDiscount(id, sessionId, discountId), { stale: TILL })

  const left = outstandingOf(bill)
  const settled = bill.status === 'SETTLED'
  const refused = t('errors.PERMISSION_DENIED')
  const adjusted = minorOf(bill.discountTotal) > 0 || minorOf(bill.serviceCharge) > 0

  return (
    <article className="stack stack--tight" aria-label={t('till.billNo', { number: bill.billNo })}>
      <div className="row row--between">
        <h3>{t('till.billNo', { number: bill.billNo })}</h3>
        <Badge tone={settled ? 'ok' : 'alert'}>{t(settled ? 'till.settled' : 'till.toPay')}</Badge>
      </div>
      <ul className="list list--tight small">
        {bill.lines.map((line) => (
          <li key={line.orderLineId?.value} className="row row--between row--nowrap">
            <span>
              {formatQuantity(line.quantityShare)}× {line.itemName}
            </span>
            <span className="num">{formatMoney(line.lineTotal)}</span>
          </li>
        ))}
      </ul>
      <dl className="facts facts--money small">
        {adjusted && (
          <>
            <dt>{t('till.subtotal')}</dt>
            <dd>{formatMoney(money(minorOf(bill.total) + minorOf(bill.discountTotal) - minorOf(bill.serviceCharge), bill.total!.currency))}</dd>
          </>
        )}
        {bill.discounts.map((discount) => (
          <Discount key={discount.id?.value} discount={discount} bill={bill}>
            {!settled && can('discount:apply') && (
              <Button small variant="quiet" disabled={removeDiscount.isPending} onClick={() => removeDiscount.mutate(discount.id!.value)}>
                {t('app.remove')}
              </Button>
            )}
          </Discount>
        ))}
        {minorOf(bill.discountTotal) > 0 && (
          <>
            <dt>{t('till.discount')}</dt>
            <dd>−{formatMoney(bill.discountTotal)}</dd>
          </>
        )}
        {minorOf(bill.serviceCharge) > 0 && (
          <>
            <dt>{t('till.service')}</dt>
            <dd>{formatMoney(bill.serviceCharge)}</dd>
          </>
        )}
        <dt>{t('till.tax')}</dt>
        <dd>{formatMoney(bill.taxTotal)}</dd>
      </dl>
      <p className="row row--between flush strong">
        <span>{t('till.total')}</span>
        <span className="num">{formatMoney(bill.total)}</span>
      </p>

      {bill.payments.length > 0 && (
        <ul className="list list--tight small" aria-label={t('till.payments')}>
          {bill.payments.map((payment) => (
            <li key={payment.id?.value} className="row row--between">
              <span>
                {t(`till.method.${payment.method}`)} <PaidAt payment={payment} />
                {minorOf(payment.refunded) > 0 && <Badge tone="warn">{t('till.refunded', { amount: formatMoney(payment.refunded) })}</Badge>}
              </span>
              <span className="row">
                <span className="num">{formatMoney(payment.amount)}</span>
                {keptOf(payment) > 0 && can('payment:refund') && (
                  <Button small variant="quiet" onClick={() => setRefunding(payment)}>
                    {t('till.refund')}
                  </Button>
                )}
              </span>
            </li>
          ))}
        </ul>
      )}
      {bill.payments.length > 0 && left > 0 && (
        <p className="row row--between flush">
          <span>{t('till.leftToPay')}</span>
          <strong className="num">{formatMoney(money(left, bill.total!.currency))}</strong>
        </p>
      )}

      <ErrorNotice error={issue.error ?? removeDiscount.error} />
      <div className="row">
        {left > 0 && session.status === 'OPEN' && (
          <>
            <Button variant="primary" disabledReason={!can('payment:take') && refused} onClick={() => setAsking('pay')}>
              {t('till.pay')}
            </Button>
            <Button disabledReason={!can('discount:apply') && t('till.managerDiscounts')} onClick={() => setAsking('discount')}>
              {t('till.discount')}
            </Button>
          </>
        )}
        {settled &&
          (bill.receiptIssued ? (
            <Button disabledReason={!can('receipt:issue') && refused} onClick={() => setAsking('receipt')}>
              {t('till.showReceipt')}
            </Button>
          ) : (
            <Button variant="primary" disabled={issue.isPending} disabledReason={!can('receipt:issue') && refused} onClick={() => issue.mutate()}>
              {t('till.issueReceipt')}
            </Button>
          ))}
      </div>

      {asking === 'pay' && <PaySheet bill={bill} onClose={() => setAsking(null)} />}
      {asking === 'discount' && <DiscountSheet bill={bill} sessionId={sessionId} onClose={() => setAsking(null)} />}
      {asking === 'receipt' && <ReceiptSheet billId={billId} onClose={() => setAsking(null)} />}
      {refunding && <RefundSheet payment={refunding} receiptIssued={bill.receiptIssued} onClose={() => setRefunding(null)} />}
    </article>
  )
}

function PaidAt({ payment }: { payment: Payment }) {
  const { timezone } = useHere()
  return <span className="dim num">{[formatTime(instantOf(payment.createdAt), timezone), payment.reference].filter(Boolean).join(' · ')}</span>
}

function Discount({ discount, bill, children }: { discount: BillDiscount; bill: Bill; children: React.ReactNode }) {
  const { currency } = useHere()
  const value = discount.kind === 'PERCENT' ? `${formatQuantity(discount.value)}%` : formatMoney(money(Math.round(Number(discount.value) * 100), currency))
  const line = bill.lines.find((candidate) => candidate.orderLineId?.value === discount.orderLineId?.value)
  return (
    <>
      <dt>
        {[value, line?.itemName, discount.reason].filter(Boolean).join(' · ')}
      </dt>
      <dd>{children}</dd>
    </>
  )
}

function DiscountSheet({ bill, sessionId, onClose }: { bill: Bill; sessionId: string; onClose: () => void }) {
  const { t } = useTranslation()
  const { id, currency } = useHere()
  const [form, setForm] = useState({ kind: 'PERCENT', value: '', lineId: '', reason: '' })
  const amount = parseAmount(form.value)
  const value = form.kind === 'PERCENT' ? parseDecimal(form.value) : amount === null ? null : (amount / 100).toFixed(2)
  const valid = Number(value) > 0 && form.reason.trim() !== ''
  const apply = useAction(
    () =>
      pos.discount(id, sessionId, bill.id!.value, {
        kind: form.kind,
        value: value ?? '',
        reason: form.reason.trim(),
        orderLineId: form.lineId ? uuid(form.lineId) : undefined,
      }),
    { stale: TILL, onDone: onClose },
  )
  return (
    <Sheet title={t('till.discount')} onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          apply.mutate()
        }}
      >
        <div className="pair">
          <Field label={t('till.discountKind')}>
            <select className="input" value={form.kind} onChange={(e) => setForm({ ...form, kind: e.target.value })}>
              <option value="PERCENT">{t('till.percent')}</option>
              <option value="AMOUNT">{t('till.amountIn', { currency })}</option>
            </select>
          </Field>
          <Field label={t('till.discountValue')}>
            <input className="input" inputMode="decimal" required value={form.value} onChange={(e) => setForm({ ...form, value: e.target.value })} />
          </Field>
        </div>
        <Field label={t('till.discountOn')}>
          <select className="input" value={form.lineId} onChange={(e) => setForm({ ...form, lineId: e.target.value })}>
            <option value="">{t('till.wholeBill')}</option>
            {bill.lines.map((line) => (
              <option key={line.orderLineId?.value} value={line.orderLineId?.value}>
                {line.itemName}
              </option>
            ))}
          </select>
        </Field>
        <Field label={t('till.discountReason')}>
          <input className="input" required maxLength={200} value={form.reason} onChange={(e) => setForm({ ...form, reason: e.target.value })} />
        </Field>
        <ErrorNotice error={apply.error} />
        <div className="row row--end">
          <Button onClick={onClose}>{t('app.cancel')}</Button>
          <Button type="submit" variant="primary" disabled={apply.isPending || !valid}>
            {t('till.applyDiscount')}
          </Button>
        </div>
      </form>
    </Sheet>
  )
}

function RefundSheet({ payment, receiptIssued, onClose }: { payment: Payment; receiptIssued: boolean; onClose: () => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const once = useActionKey()
  const currency = payment.amount!.currency
  const kept = keptOf(payment)
  const [amount, setAmount] = useState(() => amountText(money(kept, currency)))
  const [reason, setReason] = useState('')
  const minor = parseAmount(amount)
  const refund = useAction(
    () => once((key) => pos.refund(id, payment.id!.value, { amount: money(minor ?? 0, currency), reason: reason.trim() }, key)),
    { stale: TILL, onDone: onClose },
  )
  return (
    <Sheet title={t('till.refund')} onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          refund.mutate()
        }}
      >
        <p className="dim">{t(receiptIssued ? 'till.refundAfterReceipt' : 'till.refundBeforeReceipt')}</p>
        <Field label={t('till.amountIn', { currency })} hint={t('till.refundMost', { amount: formatMoney(money(kept, currency)) })}>
          <input className="input" inputMode="decimal" required value={amount} onChange={(e) => setAmount(e.target.value)} />
        </Field>
        <Field label={t('till.refundReason')}>
          <input className="input" required maxLength={200} value={reason} onChange={(e) => setReason(e.target.value)} />
        </Field>
        <ErrorNotice error={refund.error} />
        <div className="row row--end">
          <Button onClick={onClose}>{t('app.cancel')}</Button>
          <Button type="submit" variant="danger" disabled={refund.isPending || !minor || minor > kept || reason.trim() === ''}>
            {t('till.giveBack')}
          </Button>
        </div>
      </form>
    </Sheet>
  )
}
