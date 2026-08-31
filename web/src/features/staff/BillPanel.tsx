import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery } from '@tanstack/react-query'
import { create } from '@bufbuild/protobuf'
import { pos } from '@/api/endpoints'
import { useActionKey } from '@/api/idempotency'
import { useCan } from '@/auth/permissions'
import { formatMoney } from '@/lib/format'
import { MoneySchema } from '@/api/gen/reservario/common/v1/common_pb.js'
import { Button, ErrorNotice, Field, Panel, Spinner, inputStyle } from '@/components/ui'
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
      {bills.data!.bills.map((bill) => (
        <BillRow
          key={bill.id?.value}
          bill={bill}
          restaurantId={restaurantId}
          canPay={canPay}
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
  canPay,
  canIssue,
  onSettled,
  onReceipt,
}: {
  bill: Bill
  restaurantId: string
  canPay: boolean
  canIssue: boolean
  onSettled: () => void
  onReceipt: (receipt: Receipt) => void
}) {
  const { t } = useTranslation()
  const [method, setMethod] = useState('CASH')
  const [tendered, setTendered] = useState('')
  const payKey = useActionKey()
  const receiptKey = useActionKey()

  const outstanding = Number(bill.total?.amountMinor ?? 0n) - Number(bill.paid?.amountMinor ?? 0n)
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
            disabled={pay.isPending}
            disabledReason={canPay ? undefined : t('errors.PERMISSION_DENIED')}
            onClick={() => pay.mutate()}
          >
            {t('pos.pay')}
          </Button>
        </div>
      )}

      {(pay.error != null || issue.error != null || reprint.error != null) && (
        <ErrorNotice error={pay.error ?? issue.error ?? reprint.error} />
      )}
    </div>
  )
}

/**
 * The receipt, rendered from the document stored at issue.
 *
 * Never recalculated. A reprint of a bill from last month must show last month's prices and
 * last month's tax, and the only way to guarantee that is to show the bytes that were
 * frozen when the number was burned.
 */
function ReceiptView({ receipt, onClose }: { receipt: Receipt; onClose: () => void }) {
  const { t } = useTranslation()
  const document = JSON.parse(receipt.documentJson || '{}') as Record<string, unknown>

  return (
    <div role="dialog" aria-modal="true" aria-label={t('pos.receipt')} style={{ position: 'fixed', inset: 0, background: 'rgb(0 0 0 / 35%)', display: 'flex', alignItems: 'center', justifyContent: 'center', padding: 'var(--sp-4)', zIndex: 20 }}>
      <div style={{ background: '#fff', color: '#000', padding: 'var(--sp-5)', borderRadius: 'var(--radius)', width: 'min(420px, 100%)', maxHeight: '90vh', overflow: 'auto', fontFamily: 'ui-monospace, monospace', fontSize: 13 }}>
        {receipt.reprintCount > 0 && (
          <p style={{ textAlign: 'center', letterSpacing: 4, margin: '0 0 var(--sp-3)' }}>{t('pos.reprintNotice')}</p>
        )}
        <p style={{ textAlign: 'center', margin: 0 }}>
          <strong>{t('pos.receipt')} {receipt.receiptNumber}</strong>
        </p>
        <pre style={{ whiteSpace: 'pre-wrap', wordBreak: 'break-word' }}>
          {JSON.stringify(document, null, 2)}
        </pre>
        <Button onClick={onClose} style={{ width: '100%' }}>
          {t('app.close')}
        </Button>
      </div>
    </div>
  )
}
