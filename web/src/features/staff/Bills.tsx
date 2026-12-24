import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { pos } from '@/api/pos'
import { Button, ErrorNotice, Loaded, Panel, Sheet, Stepper, Tabs } from '@/components/ui'
import { formatMoney, money } from '@/lib/format'
import { useAction, useHere } from '@/routes/here'
import type { Bill } from '@/api/gen/reservario/ordering/v1/billing_service_pb.js'
import type { OrderLine, TableSession } from '@/api/gen/reservario/ordering/v1/order_service_pb.js'
import { BillCard } from './BillCard'
import { outstandingOf } from './billMath'
import { SplitByItem } from './SplitByItem'
import { TILL } from './stale'

/** The table's bills. Every sum comes from the server; none is worked out here. */
export function Bills({ session }: { session: TableSession }) {
  const { t } = useTranslation()
  const { id, can, currency } = useHere()
  const sessionId = session.id!.value
  const [splitting, setSplitting] = useState(false)
  const bills = useQuery({ queryKey: ['bills', id, sessionId], queryFn: () => pos.bills(id, sessionId) })
  const together = useAction(() => pos.split(id, sessionId, { mode: 'TOGETHER' }), { stale: TILL })
  const lines = session.orders.flatMap((order) => order.lines).filter((line) => line.status !== 'VOID')
  const paid = bills.data?.bills.some((bill) => bill.payments.length > 0)
  const refused = can('bill:split') ? paid && t('till.paidAlready') : t('errors.PERMISSION_DENIED')

  return (
    <Panel
      title={t('till.bills')}
      actions={
        session.status === 'OPEN' &&
        lines.length > 0 && (
          <>
            {(bills.data?.bills.length ?? 0) > 1 && (
              <Button small disabled={together.isPending} disabledReason={refused} onClick={() => together.mutate()}>
                {t('till.together')}
              </Button>
            )}
            <Button small disabledReason={refused} onClick={() => setSplitting(true)}>
              {t('till.split')}
            </Button>
          </>
        )
      }
    >
      <ErrorNotice error={together.error} />
      <Loaded query={bills}>
        {({ bills: all }) => (
          <div className="stack">
            {all.length > 1 && (
              <p className="row row--between flush">
                <span className="dim">{t('till.leftToPay')}</span>
                <strong className="num">{formatMoney(money(all.reduce((sum, bill) => sum + outstandingOf(bill), 0), currency))}</strong>
              </p>
            )}
            {all.map((bill) => (
              <BillCard key={bill.id?.value} bill={bill} session={session} />
            ))}
          </div>
        )}
      </Loaded>
      {splitting && bills.data && <SplitSheet sessionId={sessionId} lines={lines} bills={bills.data.bills} onClose={() => setSplitting(false)} />}
    </Panel>
  )
}

const MOST_BILLS = 12

function SplitSheet({ sessionId, lines, bills, onClose }: { sessionId: string; lines: OrderLine[]; bills: Bill[]; onClose: () => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const [mode, setMode] = useState<'EVENLY' | 'BY_ITEM'>('EVENLY')
  const [ways, setWays] = useState(2)
  const evenly = useAction(() => pos.split(id, sessionId, { mode: 'EVENLY', ways }), { stale: TILL, onDone: onClose })

  return (
    <Sheet title={t('till.split')} wide={mode === 'BY_ITEM'} onClose={onClose}>
      <div className="stack">
        <Tabs
          label={t('till.split')}
          value={mode}
          onChange={setMode}
          tabs={[
            ['EVENLY', t('till.evenly')],
            ['BY_ITEM', t('till.byItem')],
          ]}
        />
        {mode === 'EVENLY' ? (
          <>
            <div className="row row--between">
              <span>{t('till.ways')}</span>
              <Stepper label={t('till.ways')} value={ways} min={2} max={MOST_BILLS} onChange={setWays} />
            </div>
            <p className="dim flush">{t('till.evenlyHint')}</p>
            <ErrorNotice error={evenly.error} />
            <div className="row row--end">
              <Button onClick={onClose}>{t('app.cancel')}</Button>
              <Button variant="primary" disabled={evenly.isPending} onClick={() => evenly.mutate()}>
                {t('till.split')}
              </Button>
            </div>
          </>
        ) : (
          <SplitByItem sessionId={sessionId} lines={lines} bills={bills} onClose={onClose} />
        )}
      </div>
    </Sheet>
  )
}
