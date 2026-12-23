import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { pos } from '@/api/pos'
import { Badge, Button, Confirm, Empty, ErrorNotice, Field, Panel, Sheet, type Tone } from '@/components/ui'
import { formatMoney, formatQuantity, parseDecimal } from '@/lib/format'
import { useAction, useHere } from '@/routes/here'
import type { OrderLine, TableSession } from '@/api/gen/reservario/ordering/v1/order_service_pb.js'
import { TILL } from './stale'

const TONES: Record<string, Tone> = { ORDERED: 'info', FIRED: 'warn', SERVED: 'ok' }

/** Everything ordered at the table, by course. */
export function OrderLines({ session }: { session: TableSession }) {
  const { t } = useTranslation()
  const { id, can } = useHere()
  const sessionId = session.id!.value
  const open = session.status === 'OPEN'
  const [editing, setEditing] = useState<OrderLine | null>(null)
  const [voiding, setVoiding] = useState<OrderLine | null>(null)
  const [reason, setReason] = useState('')

  const fire = useAction((courseNo: number) => pos.fireCourse(id, sessionId, courseNo), { stale: TILL })
  const serve = useAction((lineId: string) => pos.serveLine(id, sessionId, lineId), { stale: TILL })
  const voidLine = useAction((lineId: string) => pos.voidLine(id, sessionId, lineId, reason.trim()), {
    stale: TILL,
    onDone: () => setVoiding(null),
  })
  const refused = !can('order:modify') && t('errors.PERMISSION_DENIED')

  const lines = session.orders.flatMap((order) => order.lines)
  const courses = [...new Set(lines.map((line) => line.courseNo))].sort((a, b) => a - b)

  return (
    <Panel title={t('till.order')}>
      {lines.length === 0 && <Empty title={t('till.nothingOrdered')} />}
      <ErrorNotice error={fire.error ?? serve.error} />
      <div className="stack">
        {courses.map((courseNo) => {
          const ofCourse = lines.filter((line) => line.courseNo === courseNo)
          return (
            <section key={courseNo} className="stack stack--tight">
              <div className="row row--between">
                <h3>{t('till.courseNo', { number: courseNo })}</h3>
                {open && ofCourse.some((line) => line.status === 'ORDERED') && (
                  <Button small variant="primary" disabled={fire.isPending} disabledReason={refused} onClick={() => fire.mutate(courseNo)}>
                    {t('till.fire')}
                  </Button>
                )}
              </div>
              <ul className="list list--tight">
                {ofCourse.map((line) => (
                  <li key={line.id?.value} className="line">
                    <span className="num">{formatQuantity(line.quantity)}×</span>
                    <span className={line.status === 'VOID' ? 'struck' : undefined}>
                      {line.itemName}
                      {line.modifiers.length > 0 && <span className="small dim"> · {line.modifiers.map((m) => m.name).join(', ')}</span>}
                      {line.note && <span className="small dim"> · {line.note}</span>}
                    </span>
                    <span className={`num${line.status === 'VOID' ? ' struck' : ''}`}>{formatMoney(line.lineTotal)}</span>
                    <span className="line__actions">
                      <Badge tone={TONES[line.status]}>{t(`till.line.${line.status}`)}</Badge>
                      {line.voidReason && <span className="small dim">{line.voidReason}</span>}
                      {open && line.status === 'ORDERED' && (
                        <Button small disabledReason={refused} onClick={() => setEditing(line)}>
                          {t('app.edit')}
                        </Button>
                      )}
                      {open && ['ORDERED', 'FIRED'].includes(line.status) && (
                        <Button small disabled={serve.isPending} disabledReason={refused} onClick={() => serve.mutate(line.id!.value)}>
                          {t('till.serve')}
                        </Button>
                      )}
                      {open && line.status !== 'VOID' && (
                        <Button
                          small
                          variant="danger"
                          disabledReason={!can('order:void') && t('till.managerVoids')}
                          onClick={() => {
                            setReason('')
                            setVoiding(line)
                          }}
                        >
                          {t('till.void')}
                        </Button>
                      )}
                    </span>
                  </li>
                ))}
              </ul>
            </section>
          )
        })}
      </div>

      {editing && <EditLine sessionId={sessionId} line={editing} onClose={() => setEditing(null)} />}
      {voiding && (
        <Confirm
          title={`${t('till.void')}: ${voiding.itemName}`}
          confirm={t('till.void')}
          busy={voidLine.isPending || reason.trim() === ''}
          error={voidLine.error}
          onConfirm={() => voidLine.mutate(voiding.id!.value)}
          onClose={() => setVoiding(null)}
        >
          <Field label={t('till.voidReason')}>
            <input className="input" maxLength={200} value={reason} onChange={(e) => setReason(e.target.value)} />
          </Field>
        </Confirm>
      )}
    </Panel>
  )
}

function EditLine({ sessionId, line, onClose }: { sessionId: string; line: OrderLine; onClose: () => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const [quantity, setQuantity] = useState(() => String(Number(line.quantity)).replace('.', ','))
  const [note, setNote] = useState(line.note)
  const parsed = parseDecimal(quantity)
  const save = useAction(() => pos.updateLine(id, sessionId, line.id!.value, { quantity: parsed ?? '', note }), {
    stale: TILL,
    onDone: onClose,
  })
  return (
    <Sheet title={line.itemName} onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          save.mutate()
        }}
      >
        <Field label={t('till.quantity')}>
          <input className="input" inputMode="decimal" required value={quantity} onChange={(e) => setQuantity(e.target.value)} />
        </Field>
        <Field label={t('till.note')}>
          <input className="input" maxLength={200} value={note} onChange={(e) => setNote(e.target.value)} />
        </Field>
        <ErrorNotice error={save.error} />
        <div className="row row--end">
          <Button onClick={onClose}>{t('app.cancel')}</Button>
          <Button type="submit" variant="primary" disabled={save.isPending || !Number(parsed)}>
            {t('app.save')}
          </Button>
        </div>
      </form>
    </Sheet>
  )
}
