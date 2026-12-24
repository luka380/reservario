import { useState } from 'react'
import { useNavigate, useParams } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { booking } from '@/api/booking'
import { pos } from '@/api/pos'
import { TimelineOf } from '@/components/TimelineOf'
import { Badge, Button, ButtonLink, ErrorNotice, Loaded, Page, Tabs } from '@/components/ui'
import { instantOf } from '@/lib/dates'
import { formatMoney, formatTime, people } from '@/lib/format'
import { useAction, useHere } from '@/routes/here'
import type { TableSession as Session } from '@/api/gen/reservario/ordering/v1/order_service_pb.js'
import { Bills } from './Bills'
import { OrderLines } from './OrderLines'
import { OrderMenu } from './OrderMenu'
import { MoveSheet } from './ReservationSheet'
import { TILL } from './stale'


type Part = 'menu' | 'order' | 'bills'

export default function TableSession() {
  const { sessionId = '' } = useParams()
  const { id } = useHere()
  const session = useQuery({ queryKey: ['session', id, sessionId], queryFn: () => pos.session(id, sessionId) })
  return (
    <Page width="wide">
      <Loaded query={session}>{(found) => <Till session={found} />}</Loaded>
    </Page>
  )
}

function Till({ session }: { session: Session }) {
  const { t } = useTranslation()
  const { id, slug, timezone, can } = useHere()
  const navigate = useNavigate()
  const sessionId = session.id!.value
  const open = session.status === 'OPEN'
  const [part, setPart] = useState<Part>('menu')
  const [moving, setMoving] = useState(false)
  const reservationId = session.reservationId?.value
  const party = useQuery({
    queryKey: ['reservations', id, 'one', reservationId],
    enabled: reservationId !== undefined && can('reservation:read'),
    queryFn: () => booking.get(reservationId!),
  })

  const askForBill = useAction(() => pos.askForBill(id, sessionId, !session.billRequested), { stale: TILL })
  const close = useAction(() => pos.close(id, sessionId), {
    stale: [...TILL, 'reservations', 'day-grid'],
    onDone: () => void navigate(`/sala/${slug}`),
  })
  const refused = t('errors.PERMISSION_DENIED')

  return (
    <>
      <header className="page__head">
        <div>
          <h1>{session.tableLabels.join(' + ')}</h1>
          <p>
            {[
              party.data?.contactName,
              people(session.guestCount),
              t('till.since', { time: formatTime(instantOf(session.openedAt), timezone) }),
            ]
              .filter(Boolean)
              .join(' · ')}
          </p>
        </div>
        <div className="row">
          {!open && <Badge>{t('till.closed')}</Badge>}
          {session.billRequested && open && <Badge tone="alert">{t('floor.state.NEEDS_BILL')}</Badge>}
          <span className="num large">{t('till.ordered', { amount: formatMoney(session.runningTotal) })}</span>
          {open && (
            <>
              <Button aria-pressed={session.billRequested} disabled={askForBill.isPending} onClick={() => askForBill.mutate()}>
                {t('till.askForBill')}
              </Button>
              {party.data?.status === 'SEATED' && (
                <Button disabledReason={!can('reservation:assign') && refused} onClick={() => setMoving(true)}>
                  {t('reservation.moveTables')}
                </Button>
              )}
              <Button disabled={close.isPending} disabledReason={!can('payment:take') && refused} onClick={() => close.mutate()}>
                {t('till.close')}
              </Button>
            </>
          )}
          <ButtonLink to={`/sala/${slug}`}>{t('till.toFloor')}</ButtonLink>
        </div>
      </header>
      <ErrorNotice error={askForBill.error ?? close.error} />

      <div className="till__tabs">
        <Tabs<Part>
          label={t('till.parts')}
          value={part}
          onChange={setPart}
          tabs={[
            ['menu', t('till.menu')],
            ['order', t('till.order')],
            ['bills', t('till.bills')],
          ]}
        />
      </div>
      <div className="split till" data-part={part}>
        <div className="till__menu">{open ? <OrderMenu sessionId={sessionId} onAdded={() => setPart('order')} /> : <History sessionId={sessionId} />}</div>
        <div className="stack">
          <div className="till__order">
            <OrderLines session={session} />
          </div>
          <div className="till__bills">
            <Bills session={session} />
          </div>
        </div>
      </div>
      {open && <History sessionId={sessionId} />}
      {moving && party.data && <MoveSheet reservation={party.data} onClose={() => setMoving(false)} />}
    </>
  )
}

function History({ sessionId }: { sessionId: string }) {
  const { id, timezone, can } = useHere()
  return can('timeline:read') ? <TimelineOf restaurantId={id} streamType="SESSION" streamId={sessionId} timezone={timezone} /> : null
}
