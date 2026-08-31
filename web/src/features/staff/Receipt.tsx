import { useTranslation } from 'react-i18next'
import { Button } from '@/components/ui'
import type { Receipt as ReceiptMessage } from '@/api/gen/reservario/ordering/v1/billing_service_pb.js'

/**
 * The receipt as it was issued.
 *
 * Rendered from `documentJson` — the bytes frozen when the number was burned — and never
 * recalculated. A reprint of a bill from last month has to show last month's prices and last
 * month's tax, and reading the stored document is the only way to guarantee that. If the
 * document cannot be parsed the honest thing is to say so, not to reconstruct it.
 */
interface Document {
  receiptNumber?: string
  issuedAt?: string
  tables?: string[]
  guestCount?: number
  currency?: string
  subtotal?: string
  taxTotal?: string
  discountTotal?: string
  serviceCharge?: string
  total?: string
  lines?: {
    name?: string
    quantity?: string
    unitPrice?: string
    lineTotal?: string
    taxPercent?: string
    modifiers?: string[]
  }[]
  payments?: { method?: string; amount?: string }[]
}

export function ReceiptView({ receipt, onClose }: { receipt: ReceiptMessage; onClose: () => void }) {
  const { t } = useTranslation()

  let document: Document | null = null
  try {
    document = JSON.parse(receipt.documentJson || '{}') as Document
  } catch {
    document = null
  }

  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-label={`${t('pos.receipt')} ${receipt.receiptNumber}`}
      style={{
        position: 'fixed',
        inset: 0,
        background: 'rgb(20 16 12 / 55%)',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        padding: 'var(--sp-4)',
        zIndex: 20,
      }}
      onClick={(event) => event.target === event.currentTarget && onClose()}
    >
      <div
        className="receipt"
        style={{
          background: '#fff',
          color: '#111',
          width: 'min(320px, 100%)',
          maxHeight: '90vh',
          overflow: 'auto',
          padding: 'var(--sp-5)',
          borderRadius: 'var(--radius)',
          boxShadow: 'var(--shadow-lg)',
          fontFamily: 'var(--font-mono)',
          fontSize: 12,
          lineHeight: 1.4,
        }}
      >
        {document === null ? (
          <p>{t('pos.unreadable')}</p>
        ) : (
          <>
            <header style={{ textAlign: 'center', marginBottom: 'var(--sp-3)' }}>
              <div style={{ fontWeight: 700, fontSize: 14, letterSpacing: '0.04em' }}>TRI ŠEŠIRA</div>
              <div>Skadarska 29, Beograd</div>
              {receipt.reprintCount > 0 && (
                // Said loudly, because a copy that looks like an original is a receipt
                // somebody can present twice.
                <div style={{ marginTop: 'var(--sp-2)', letterSpacing: '0.35em', fontWeight: 700 }}>
                  {t('pos.reprintNotice')}
                </div>
              )}
            </header>

            <Rule />
            <Row label={t('pos.receipt')} value={document.receiptNumber ?? receipt.receiptNumber} />
            <Row label={t('pos.issuedAt')} value={formatIssued(document.issuedAt)} />
            <Row label={t('pos.table')} value={(document.tables ?? []).join(' + ')} />
            {document.guestCount ? <Row label={t('pos.guests')} value={String(document.guestCount)} /> : null}
            <Rule />

            {(document.lines ?? []).map((line, index) => (
              <div key={index} style={{ margin: '2px 0' }}>
                <Row
                  label={`${trimQuantity(line.quantity)}× ${line.name ?? ''}`}
                  value={amount(line.lineTotal, document!.currency)}
                />
                {(line.modifiers ?? []).length > 0 && (
                  <div style={{ paddingLeft: 12, color: '#555' }}>+ {(line.modifiers ?? []).join(', ')}</div>
                )}
              </div>
            ))}

            <Rule />
            <Row label={t('pos.subtotal')} value={amount(document.subtotal, document.currency)} />
            {Number(document.discountTotal ?? 0) > 0 && (
              <Row label={t('pos.discount')} value={`−${amount(document.discountTotal, document.currency)}`} />
            )}
            <Row label={`${t('pos.tax')}`} value={amount(document.taxTotal, document.currency)} />
            {Number(document.serviceCharge ?? 0) > 0 && (
              <Row label={t('pos.service')} value={amount(document.serviceCharge, document.currency)} />
            )}
            <Rule />
            <Row label={t('pos.total')} value={amount(document.total, document.currency)} strong />
            {(document.payments ?? []).map((payment, index) => (
              <Row
                key={index}
                label={`${t('pos.paidWith')} — ${t(`pos.method.${payment.method}`, { defaultValue: payment.method ?? '' })}`}
                value={amount(payment.amount, document!.currency)}
              />
            ))}
            <Rule />
            <p style={{ textAlign: 'center', marginBottom: 0 }}>{t('pos.thanks')}</p>
          </>
        )}

        <div className="receipt__hide-in-print" style={{ display: 'flex', gap: 'var(--sp-2)', marginTop: 'var(--sp-4)' }}>
          <Button onClick={() => window.print()} style={{ flex: 1 }}>
            {t('pos.print')}
          </Button>
          <Button variant="primary" onClick={onClose} style={{ flex: 1 }}>
            {t('app.close')}
          </Button>
        </div>
      </div>
    </div>
  )
}

function Row({ label, value, strong }: { label: string; value?: string; strong?: boolean }) {
  return (
    <div style={{ display: 'flex', justifyContent: 'space-between', gap: 8, fontWeight: strong ? 700 : 400 }}>
      <span>{label}</span>
      <span style={{ whiteSpace: 'nowrap' }}>{value}</span>
    </div>
  )
}

function Rule() {
  return <div aria-hidden style={{ borderTop: '1px dashed #999', margin: '6px 0' }} />
}

/** The document stores decimals as text, exactly as they were computed. */
function amount(value: string | undefined, currency = 'RSD'): string {
  if (value === undefined) return ''
  const parsed = Number(value)
  if (!Number.isFinite(parsed)) return value
  return `${new Intl.NumberFormat('sr-RS', { minimumFractionDigits: 2 }).format(parsed)} ${currency}`
}

function trimQuantity(quantity: string | undefined): string {
  const parsed = Number(quantity ?? '1')
  return Number.isFinite(parsed) ? new Intl.NumberFormat('sr-RS', { maximumFractionDigits: 3 }).format(parsed) : '1'
}

function formatIssued(issuedAt: string | undefined): string {
  if (!issuedAt) return ''
  const at = new Date(issuedAt)
  return Number.isNaN(at.getTime())
    ? issuedAt
    : new Intl.DateTimeFormat('sr-RS', {
        dateStyle: 'short',
        timeStyle: 'short',
        timeZone: 'Europe/Belgrade',
      }).format(at)
}
