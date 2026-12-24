import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { pos } from '@/api/pos'
import { Badge, Button, ButtonLink, Empty, Field, Loaded, Page, Panel } from '@/components/ui'
import { instantOf, type IsoDate } from '@/lib/dates'
import { formatDay, formatMoney, formatTime, minorOf, money } from '@/lib/format'
import { useHere, useServiceDate } from '@/routes/here'
import { ReceiptSheet } from './ReceiptSheet'

/** The receipts of a day, for finding one again or giving money back. */
export default function Receipts() {
  const { t } = useTranslation()
  const { id, slug, timezone, currency, can } = useHere()
  const today = useServiceDate()
  const [chosen, setDate] = useState<IsoDate | null>(null)
  const date = chosen ?? today
  const [billId, setBillId] = useState<string | null>(null)
  const receipts = useQuery({ queryKey: ['receipts', id, date], queryFn: () => pos.receiptsOf(id, date) })

  return (
    <Page title={t('pages.receipts')} subtitle={formatDay(date)}>
      <Field label={t('booking.date')}>
        <input className="input input--auto" type="date" max={today} value={date} onChange={(e) => e.target.value && setDate(e.target.value)} />
      </Field>
      <Loaded query={receipts}>
        {({ receipts: issued }) =>
          issued.length === 0 ? (
            <Empty title={t('receipts.none')} />
          ) : (
            <Panel
              title={t('receipts.count', { count: issued.length })}
              actions={
                <strong className="num">
                  {formatMoney(money(issued.reduce((sum, receipt) => sum + minorOf(receipt.total) - minorOf(receipt.refunded), 0), currency))}
                </strong>
              }
            >
              <ul className="list">
                {issued.map((receipt) => (
                  <li key={receipt.billId?.value} className="row row--between">
                    <span>
                      <strong>{receipt.receiptNumber}</strong>{' '}
                      <span className="dim">
                        {formatTime(instantOf(receipt.issuedAt), timezone)} · {receipt.tableLabels.join(' + ')}
                      </span>{' '}
                      {minorOf(receipt.refunded) > 0 && <Badge tone="warn">{t('till.refunded', { amount: formatMoney(receipt.refunded) })}</Badge>}
                    </span>
                    <span className="row">
                      <span className="num">{formatMoney(receipt.total)}</span>
                      <Button small onClick={() => setBillId(receipt.billId!.value)}>
                        {t('till.showReceipt')}
                      </Button>
                      {can('order:create') && (
                        <ButtonLink small to={`/sala/${slug}/sto/${receipt.sessionId!.value}`}>
                          {t('receipts.openTable')}
                        </ButtonLink>
                      )}
                    </span>
                  </li>
                ))}
              </ul>
            </Panel>
          )
        }
      </Loaded>
      {billId && <ReceiptSheet billId={billId} onClose={() => setBillId(null)} />}
    </Page>
  )
}
