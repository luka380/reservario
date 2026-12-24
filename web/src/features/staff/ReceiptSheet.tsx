import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { pos } from '@/api/pos'
import { Button, ErrorNotice, Loaded, Sheet } from '@/components/ui'
import { formatDateTime, formatDecimal, formatQuantity } from '@/lib/format'
import { useAction, useHere } from '@/routes/here'
import type { Receipt } from '@/api/gen/reservario/ordering/v1/billing_service_pb.js'

/** The receipt's document as ordering-service wrote it when the number was given out. */
export interface ReceiptDocument {
  /** Receipts from before there was a tax number do not say what it is. */
  restaurant: { name: string; address: string | null; city: string | null; taxNumber?: string | null }
  receiptNumber: string
  issuedAt: string
  timezone: string
  currency: string
  tables: string[]
  guestCount: number
  lines: { name: string; quantity: string; unitPrice: string; taxPercent: string; lineTotal: string; modifiers: string[] }[]
  subtotal: string
  discountTotal: string
  taxTotal: string
  serviceCharge: string
  total: string
  payments: { method: string; amount: string; tendered: string | null; change: string | null }[]
  discounts: { kind: string; value: string; reason: string; item: string | null }[]
}

export function ReceiptSheet({ billId, onClose }: { billId: string; onClose: () => void }) {
  const { t } = useTranslation()
  const { id, can } = useHere()
  const receipt = useQuery({ queryKey: ['receipts', id, 'one', billId], queryFn: () => pos.receipt(id, billId) })
  const reprint = useAction(() => pos.reprint(id, billId), { stale: ['receipts', 'timeline'], onDone: () => window.print() })

  return (
    <Sheet title={t('receipt.title')} onClose={onClose}>
      <Loaded query={receipt}>
        {(issued) => (
          <div className="stack">
            <PrintedReceipt receipt={reprint.data ?? issued} />
            <ErrorNotice error={reprint.error} />
            <div className="row row--end no-print">
              <Button variant="primary" onClick={() => window.print()}>
                {t('receipt.print')}
              </Button>
              <Button
                disabled={reprint.isPending}
                disabledReason={!can('receipt:reprint') && t('errors.PERMISSION_DENIED')}
                onClick={() => reprint.mutate()}
              >
                {t('receipt.copy')}
              </Button>
            </div>
          </div>
        )}
      </Loaded>
    </Sheet>
  )
}

/**
 * Drawn from the stored document and nothing else, so a copy printed a year from now says
 * what the first one did, whatever has since happened to the prices or the restaurant's name.
 */
export function PrintedReceipt({ receipt }: { receipt: Receipt }) {
  const { t } = useTranslation()
  const doc = JSON.parse(receipt.documentJson) as ReceiptDocument
  const amount = (value: string) => formatDecimal(Number(value), doc.currency)
  const minor = (value: string) => Math.round(Number(value) * 100)
  // What the dishes come to, so that the column adds up from the top to the total.
  const before = minor(doc.total) + minor(doc.discountTotal) - minor(doc.serviceCharge)
  const adjusted = before !== minor(doc.total)

  return (
    <article className="receipt" aria-label={`${t('receipt.title')} ${doc.receiptNumber}`}>
      <header>
        <p className="strong">{doc.restaurant.name}</p>
        {doc.restaurant.address && <p>{doc.restaurant.address}</p>}
        {doc.restaurant.city && <p>{doc.restaurant.city}</p>}
        {doc.restaurant.taxNumber && <p>{t('receipt.taxNumber', { number: doc.restaurant.taxNumber })}</p>}
        {receipt.reprintCount > 0 && <p className="strong">{t('receipt.isCopy', { number: receipt.reprintCount })}</p>}
      </header>
      <hr />
      <Line label={t('receipt.number')} value={doc.receiptNumber} />
      <Line label={t('receipt.issued')} value={formatDateTime(doc.issuedAt, doc.timezone)} />
      <Line label={t('receipt.table')} value={doc.tables.join(' + ')} />
      <Line label={t('receipt.guests')} value={String(doc.guestCount)} />
      <hr />
      {doc.lines.map((line, index) => (
        <div key={index}>
          <p>{[line.name, ...line.modifiers].join(' + ')}</p>
          <Line label={`${formatQuantity(line.quantity)} × ${amount(line.unitPrice)}`} value={amount(line.lineTotal)} />
        </div>
      ))}
      <hr />
      {adjusted && <Line label={t('till.subtotal')} value={formatDecimal(before / 100, doc.currency)} />}
      {doc.discounts.map((discount, index) => (
        <p key={index}>
          {[
            discount.kind === 'PERCENT' ? `−${formatQuantity(discount.value)}%` : `−${amount(discount.value)}`,
            discount.item,
            discount.reason,
          ]
            .filter(Boolean)
            .join(' ')}
        </p>
      ))}
      {Number(doc.discountTotal) > 0 && <Line label={t('till.discount')} value={`−${amount(doc.discountTotal)}`} />}
      {Number(doc.serviceCharge) > 0 && <Line label={t('till.service')} value={amount(doc.serviceCharge)} />}
      <div className="receipt__total">
        <Line label={t('till.total')} value={amount(doc.total)} />
      </div>
      <Line label={t('till.tax')} value={amount(doc.taxTotal)} />
      <hr />
      {doc.payments.map((payment, index) => (
        <div key={index}>
          <Line label={t(`till.method.${payment.method}`)} value={amount(payment.tendered ?? payment.amount)} />
          {Number(payment.change) > 0 && <Line label={t('till.change')} value={amount(payment.change!)} />}
        </div>
      ))}
      <hr />
      <footer>
        <p>{t('receipt.thanks')}</p>
        <p>{t('receipt.notFiscal')}</p>
      </footer>
    </article>
  )
}

const Line = ({ label, value }: { label: string; value: string }) => (
  <p className="receipt__line">
    <span>{label}</span>
    <span>{value}</span>
  </p>
)
