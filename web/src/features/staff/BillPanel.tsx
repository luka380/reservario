import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery } from '@tanstack/react-query'
import { create } from '@bufbuild/protobuf'
import { pos } from '@/api/endpoints'
import { useActionKey } from '@/api/idempotency'
import { useCan } from '@/auth/permissions'
import { formatMoney } from '@/lib/format'
import { MoneySchema } from '@/api/gen/reservario/common/v1/common_pb.js'
import { Button, ErrorNotice, Field, Panel, Sheet, Spinner, inputStyle } from '@/components/ui'
import { outstandingOf } from './bills'
import { ReceiptView } from './Receipt'
import type { Bill, Receipt } from '@/api/gen/reservario/ordering/v1/billing_service_pb.js'

/**
 * The bills on a table, and the way they get paid.
 *
 * Splitting is a server operation, not a client one: the totals have to come out of the
 * same arithmetic that produced the original, or a three-way split will be off by a dinar
 * and the till will not balance. The client asks for a split and renders what comes back.
 */
export function BillPanel({
  restaurantId,
  sessionId,
  onChanged,
}: {
  restaurantId: string
  sessionId: string
  onChanged: () => void
}) {
  const { t } = useTranslation()
  const [receipt, setReceipt] = useState<Receipt | null>(null)
  const canSplit = useCan('bill:split', restaurantId)
  const canPay = useCan('payment:take', restaurantId)
  const canDiscount = useCan('discount:apply', restaurantId)
  const canIssue = useCan('receipt:issue', restaurantId)

  const bills = useQuery({
    queryKey: ['bills', restaurantId, sessionId],
    queryFn: () => pos.bills(restaurantId, sessionId),
  })

  const split = useMutation({
    mutationFn: (ways: number) => pos.split(restaurantId, sessionId, { mode: 'EVENLY', ways }),
    onSuccess: () => {
      void bills.refetch()
      onChanged()
    },
  })

  if (bills.isPending) return <Spinner />
  if (bills.error) return <ErrorNotice error={bills.error} />

  return (
    <Panel
      title={t('pos.total')}
      actions={
        <SplitControl
          canSplit={canSplit}
          busy={split.isPending}
          onSplit={(ways) => split.mutate(ways)}
        />
      }
    >
      {split.error != null && <ErrorNotice error={split.error} />}
      {bills.data.bills.map((bill) => (
        <BillRow
          key={bill.id?.value}
          bill={bill}
          restaurantId={restaurantId}
          sessionId={sessionId}
          canPay={canPay}
          canDiscount={canDiscount}
          canIssue={canIssue}
          onSettled={() => {
            void bills.refetch()
            onChanged()
          }}
          onReceipt={setReceipt}
        />
      ))}
      {receipt && <ReceiptView receipt={receipt} onClose={() => setReceipt(null)} />}
    </Panel>
  )
}

function SplitControl({
  canSplit,
  busy,
  onSplit,
}: {
  canSplit: boolean
  busy: boolean
  onSplit: (ways: number) => void
}) {
  const { t } = useTranslation()
  const [ways, setWays] = useState(2)

  return (
    <span style={{ display: 'flex', gap: 'var(--sp-2)', alignItems: 'center' }}>
      <label style={{ fontSize: 'var(--fs-sm)' }}>
        <span className="sr-only">{t('pos.ways')}</span>
        <input
          type="number"
          min={2}
          max={12}
          value={ways}
          onChange={(e) => setWays(+e.target.value)}
          style={{ ...inputStyle, width: 64 }}
        />
      </label>
      <Button
        disabled={busy}
        disabledReason={canSplit ? undefined : t('errors.PERMISSION_DENIED')}
        onClick={() => onSplit(ways)}
      >
        {t('pos.splitEvenly')}
      </Button>
    </span>
  )
}

function BillRow({
  bill,
  restaurantId,
  sessionId,
  canPay,
  canDiscount,
  canIssue,
  onSettled,
  onReceipt,
}: {
  bill: Bill
  restaurantId: string
  sessionId: string
  canPay: boolean
  canDiscount: boolean
  canIssue: boolean
  onSettled: () => void
  onReceipt: (receipt: Receipt) => void
}) {
  const { t } = useTranslation()
  const [method, setMethod] = useState('CASH')
  const [tendered, setTendered] = useState('')
  const [discounting, setDiscounting] = useState(false)
  const payKey = useActionKey()
  const receiptKey = useActionKey()

  const outstanding = outstandingOf(bill)
  const tenderedMinor = Math.round((parseFloat(tendered) || 0) * 100)
  const change = method === 'CASH' && tenderedMinor > outstanding ? tenderedMinor - outstanding : 0

  const pay = useMutation({
    mutationFn: () =>
      pos.pay(
        restaurantId,
        bill.id!.value,
        {
          method,
          amount: { amountMinor: String(outstanding), currency: bill.total?.currency ?? 'RSD' },
          tendered:
            method === 'CASH'
              ? { amountMinor: String(tenderedMinor || outstanding), currency: bill.total?.currency ?? 'RSD' }
              : undefined,
        },
        payKey.current(),
      ),
    onSuccess: () => {
      payKey.done()
      setTendered('')
      onSettled()
    },
  })

  const issue = useMutation({
    mutationFn: () => pos.issueReceipt(restaurantId, bill.id!.value, receiptKey.current()),
    onSuccess: (issued) => {
      receiptKey.done()
      onReceipt(issued)
      onSettled()
    },
  })

  const reprint = useMutation({
    mutationFn: () => pos.reprint(restaurantId, bill.id!.value),
    onSuccess: onReceipt,
  })

  const discount = useMutation({
    mutationFn: (body: DiscountInput) => pos.discount(restaurantId, sessionId, bill.id!.value, body),
    onSuccess: () => {
      setDiscounting(false)
      onSettled()
    },
  })

  const settled = bill.status === 'SETTLED'

  return (
    <div style={{ borderTop: '1px solid var(--c-border)', paddingTop: 'var(--sp-3)', marginTop: 'var(--sp-3)' }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'baseline' }}>
        <strong>#{bill.billNo}</strong>
        <span>{formatMoney(bill.total)}</span>
      </div>

      <dl style={{ display: 'grid', gridTemplateColumns: 'auto 1fr', gap: '2px var(--sp-3)', margin: 'var(--sp-2) 0', fontSize: 'var(--fs-sm)', color: 'var(--c-text-dim)' }}>
        <dt>{t('pos.total')}</dt>
        <dd style={{ margin: 0, textAlign: 'right' }}>{formatMoney(bill.subtotal)}</dd>
        {Number(bill.discountTotal?.amountMinor ?? 0n) > 0 && (
          <>
            <dt>{t('pos.discount')}</dt>
            <dd style={{ margin: 0, textAlign: 'right' }}>−{formatMoney(bill.discountTotal)}</dd>
          </>
        )}
        <dt>PDV</dt>
        <dd style={{ margin: 0, textAlign: 'right' }}>{formatMoney(bill.taxTotal)}</dd>
      </dl>

      {settled ? (
        <div style={{ display: 'flex', gap: 'var(--sp-2)' }}>
          <Button
            disabled={issue.isPending}
            disabledReason={canIssue ? undefined : t('errors.PERMISSION_DENIED')}
            onClick={() => issue.mutate()}
          >
            {t('pos.issueReceipt')}
          </Button>
          <Button disabled={reprint.isPending} onClick={() => reprint.mutate()}>
            {t('pos.reprint')}
          </Button>
        </div>
      ) : (
        <div style={{ display: 'flex', gap: 'var(--sp-2)', alignItems: 'flex-end', flexWrap: 'wrap' }}>
          <Field label={t('pos.methodLabel')}>
            <select value={method} onChange={(e) => setMethod(e.target.value)} style={{ ...inputStyle, width: 130 }}>
              {['CASH', 'CARD', 'VOUCHER'].map((m) => (
                <option key={m} value={m}>
                  {t(`pos.method.${m}`)}
                </option>
              ))}
            </select>
          </Field>
          {method === 'CASH' && (
            <Field label={t('pos.tendered')}>
              <input
                type="number"
                step="0.01"
                value={tendered}
                onChange={(e) => setTendered(e.target.value)}
                style={{ ...inputStyle, width: 130 }}
              />
            </Field>
          )}
          {change > 0 && (
            <p style={{ margin: 0, alignSelf: 'center' }}>
              {t('pos.change')}:{' '}
              <strong>
                {formatMoney(create(MoneySchema, { amountMinor: BigInt(change), currency: bill.total?.currency ?? 'RSD' }))}
              </strong>
            </p>
          )}
          <Button
            variant="primary"
            disabled={pay.isPending || outstanding <= 0}
            disabledReason={canPay ? undefined : t('errors.PERMISSION_DENIED')}
            onClick={() => pay.mutate()}
          >
            {t('pos.pay')}
          </Button>
          <Button
            disabled={outstanding <= 0}
            disabledReason={canDiscount ? undefined : t('pos.discountNeedsPermission')}
            onClick={() => setDiscounting(true)}
          >
            {t('pos.discount')}
          </Button>
        </div>
      )}

      {discounting && (
        <DiscountSheet
          busy={discount.isPending}
          error={discount.error}
          onCancel={() => {
            discount.reset()
            setDiscounting(false)
          }}
          onConfirm={(body) => discount.mutate(body)}
        />
      )}

      {(pay.error != null || issue.error != null || reprint.error != null) && (
        <ErrorNotice error={pay.error ?? issue.error ?? reprint.error} />
      )}
    </div>
  )
}

interface DiscountInput {
  kind: 'PERCENT' | 'AMOUNT'
  value: string
  reason: string
}

/**
 * A discount, with the reason the timeline will repeat.
 *
 * The value stays the text that was typed. The server does the arithmetic in decimals, and a
 * trip through a JavaScript number on the way is how a dinar goes missing.
 */
function DiscountSheet({
  busy,
  error,
  onCancel,
  onConfirm,
}: {
  busy: boolean
  error: unknown
  onCancel: () => void
  onConfirm: (body: DiscountInput) => void
}) {
  const { t } = useTranslation()
  const [kind, setKind] = useState<DiscountInput['kind']>('PERCENT')
  const [value, setValue] = useState('')
  const [reason, setReason] = useState('')
  const valid = Number(value) > 0 && (kind === 'AMOUNT' || Number(value) <= 100) && reason.trim().length > 0

  return (
    <Sheet label={t('pos.discount')}>
      <h2 style={{ marginTop: 0 }}>{t('pos.discount')}</h2>
      <div style={{ display: 'flex', gap: 'var(--sp-3)' }}>
        <Field label={t('pos.discountKindLabel')}>
          <select
            value={kind}
            onChange={(e) => setKind(e.target.value as DiscountInput['kind'])}
            style={{ ...inputStyle, width: 130 }}
          >
            <option value="PERCENT">{t('pos.discountKind.PERCENT')}</option>
            <option value="AMOUNT">{t('pos.discountKind.AMOUNT')}</option>
          </select>
        </Field>
        <Field label={t('pos.discountValue')}>
          <input
            type="number"
            min={0}
            max={kind === 'PERCENT' ? 100 : undefined}
            step="0.01"
            value={value}
            onChange={(e) => setValue(e.target.value)}
            style={{ ...inputStyle, width: 130 }}
            autoFocus
          />
        </Field>
      </div>
      <Field label={t('pos.discountReason')}>
        <input value={reason} onChange={(e) => setReason(e.target.value)} style={inputStyle} />
      </Field>
      {error != null && <ErrorNotice error={error} />}
      <div style={{ display: 'flex', gap: 'var(--sp-2)', justifyContent: 'flex-end' }}>
        <Button onClick={onCancel}>{t('app.cancel')}</Button>
        <Button variant="primary" disabled={busy || !valid} onClick={() => onConfirm({ kind, value, reason: reason.trim() })}>
          {t('app.confirm')}
        </Button>
      </div>
    </Sheet>
  )
}
