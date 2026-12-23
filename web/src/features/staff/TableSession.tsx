import { useState } from 'react'
import { useParams } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { menu as menuApi, pos, restaurants } from '@/api/endpoints'
import { useActionKey } from '@/api/idempotency'
import { useCan } from '@/auth/permissions'
import { useEventStream } from '@/lib/useEventStream'
import { formatMoney, formatQuantity } from '@/lib/format'
import { Button, ErrorNotice, Field, Panel, Sheet, Spinner, inputStyle } from '@/components/ui'
import type { MenuItem, ModifierGroup } from '@/api/gen/reservario/ordering/v1/menu_service_pb.js'
import type { OrderLine } from '@/api/gen/reservario/ordering/v1/order_service_pb.js'
import { BillPanel } from './BillPanel'
import { CloseTable } from './CloseTable'
import { MoveTable } from './MoveTable'

export default function TableSession() {
  const { slug = '', sessionId = '' } = useParams()
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const [sheetItem, setSheetItem] = useState<MenuItem | null>(null)
  const [voidingLine, setVoidingLine] = useState<OrderLine | null>(null)

  const restaurant = useQuery({ queryKey: ['restaurant', slug], queryFn: () => restaurants.get(slug) })
  const restaurantId = restaurant.data?.id?.value
  const canVoid = useCan('order:void', restaurantId)
  const canServe = useCan('order:modify', restaurantId)
  useEventStream(restaurantId)

  const session = useQuery({
    queryKey: ['session', restaurantId, sessionId],
    enabled: Boolean(restaurantId),
    queryFn: () => pos.session(restaurantId!, sessionId),
  })

  const menu = useQuery({
    queryKey: ['menu', restaurantId],
    enabled: Boolean(restaurantId),
    queryFn: () => menuApi.get(restaurantId!),
  })

  const invalidate = () => {
    void queryClient.invalidateQueries({ queryKey: ['session', restaurantId, sessionId] })
    void queryClient.invalidateQueries({ queryKey: ['bills', restaurantId, sessionId] })
  }

  const addKey = useActionKey()
  const addLines = useMutation({
    mutationFn: (lines: unknown[]) => pos.addLines(restaurantId!, sessionId, lines, addKey.current()),
    onSuccess: () => {
      addKey.done()
      setSheetItem(null)
      invalidate()
    },
  })

  const voidLine = useMutation({
    mutationFn: ({ lineId, reason }: { lineId: string; reason: string }) =>
      pos.voidLine(restaurantId!, sessionId, lineId, reason),
    onSuccess: () => {
      setVoidingLine(null)
      invalidate()
    },
  })

  const fire = useMutation({
    mutationFn: (courseNo: number) => pos.fireCourse(restaurantId!, sessionId, courseNo),
    onSuccess: invalidate,
  })

  const serve = useMutation({
    mutationFn: (lineId: string) => pos.serveLine(restaurantId!, sessionId, lineId),
    onSuccess: invalidate,
  })

  if (restaurant.isPending || session.isPending) return <Spinner />
  if (restaurant.error) return <ErrorNotice error={restaurant.error} />
  if (session.error) return <ErrorNotice error={session.error} />

  const open = session.data
  // A table can carry more than one order — a second round started by another server — and
  // the screen shows them as one list, which is how the table experiences it.
  const lines: OrderLine[] = open.orders.flatMap((order) => order.lines)
  const courses = [...new Set(lines.map((line) => line.courseNo))].sort((a, b) => a - b)

  return (
    <div style={{ display: 'grid', gridTemplateColumns: 'minmax(0, 1fr) minmax(340px, 420px)', gap: 'var(--sp-4)', padding: 'var(--sp-4)', alignItems: 'start' }}>
      <Panel title={t('pos.menu')}>
        {menu.isPending && <Spinner />}
        {menu.data?.sections.map((section) => (
          <div key={section.id?.value} style={{ marginBottom: 'var(--sp-4)' }}>
            <h3 style={{ fontSize: 'var(--fs-base)', margin: '0 0 var(--sp-2)' }}>{section.name}</h3>
            <div style={{ display: 'grid', gap: 'var(--sp-2)', gridTemplateColumns: 'repeat(auto-fill, minmax(180px, 1fr))' }}>
              {section.items.map((item) => (
                <Button
                  key={item.id?.value}
                  onClick={() => setSheetItem(item)}
                  disabled={!item.available}
                  disabledReason={item.available ? undefined : t('menuAdmin.unavailable')}
                  style={{ flexDirection: 'column', alignItems: 'flex-start', padding: 'var(--sp-2) var(--sp-3)', height: 'auto', minHeight: 'var(--tap)' }}
                >
                  <span>{item.name}</span>
                  <span style={{ color: 'var(--c-text-dim)', fontSize: 'var(--fs-sm)' }}>{formatMoney(item.price)}</span>
                </Button>
              ))}
            </div>
          </div>
        ))}
      </Panel>

      <div style={{ display: 'grid', gap: 'var(--sp-4)' }}>
        <Panel
          title={`${t('pos.order')} · ${open.tableLabels.join(' + ')}`}
          actions={<strong>{formatMoney(open.runningTotal)}</strong>}
        >
          {lines.length === 0 && <p style={{ color: 'var(--c-text-dim)' }}>{t('pos.emptyOrder')}</p>}

          {courses.map((courseNo) => (
            <div key={courseNo} style={{ marginBottom: 'var(--sp-3)' }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                <strong style={{ fontSize: 'var(--fs-sm)', color: 'var(--c-text-dim)' }}>
                  {t('pos.course', { number: courseNo })}
                </strong>
                <Button onClick={() => fire.mutate(courseNo)} disabled={fire.isPending}>
                  {t('pos.fire')}
                </Button>
              </div>
              {lines
                .filter((line) => line.courseNo === courseNo)
                .map((line) => (
                  <OrderRow
                    key={line.id?.value}
                    line={line}
                    canVoid={canVoid}
                    canServe={canServe && !serve.isPending}
                    onVoid={() => setVoidingLine(line)}
                    onServe={() => serve.mutate(line.id!.value)}
                  />
                ))}
            </div>
          ))}

          {(addLines.error != null || voidLine.error != null || fire.error != null || serve.error != null) && (
            <ErrorNotice error={addLines.error ?? voidLine.error ?? fire.error ?? serve.error} />
          )}
        </Panel>

        <BillPanel restaurantId={restaurantId!} sessionId={sessionId} onChanged={invalidate} />
        <div style={{ display: 'grid', gap: 'var(--sp-2)', gridTemplateColumns: '1fr 1fr', alignItems: 'start' }}>
          <MoveTable restaurantId={restaurantId!} session={open} />
          <CloseTable slug={slug} restaurantId={restaurantId!} session={open} />
        </div>
      </div>

      {sheetItem && (
        <ModifierSheet
          item={sheetItem}
          onCancel={() => setSheetItem(null)}
          onAdd={(line) => addLines.mutate([line])}
          busy={addLines.isPending}
        />
      )}

      {voidingLine && (
        <VoidSheet
          line={voidingLine}
          onCancel={() => setVoidingLine(null)}
          onConfirm={(reason) => voidLine.mutate({ lineId: voidingLine.id!.value, reason })}
          busy={voidLine.isPending}
        />
      )}
    </div>
  )
}

function OrderRow({
  line,
  canVoid,
  canServe,
  onVoid,
  onServe,
}: {
  line: OrderLine
  canVoid: boolean
  canServe: boolean
  onVoid: () => void
  onServe: () => void
}) {
  const { t } = useTranslation()
  const voided = line.status === 'VOID'

  return (
    <div
      style={{
        display: 'flex',
        alignItems: 'center',
        gap: 'var(--sp-2)',
        padding: 'var(--sp-1) 0',
        opacity: voided ? 0.5 : 1,
        textDecoration: voided ? 'line-through' : 'none',
      }}
    >
      <span style={{ minWidth: 34 }}>{formatQuantity(line.quantity)}×</span>
      <span style={{ flex: 1 }}>
        {line.itemName}
        {line.modifiers.length > 0 && (
          <span style={{ color: 'var(--c-text-dim)', fontSize: 'var(--fs-sm)' }}>
            {' '}
            · {line.modifiers.map((m) => m.name).join(', ')}
          </span>
        )}
        {line.note && <span style={{ color: 'var(--c-text-dim)', fontSize: 'var(--fs-sm)' }}> · {line.note}</span>}
      </span>
      <span>{formatMoney(line.lineTotal)}</span>
      {line.status === 'SERVED' && (
        <span style={{ color: 'var(--c-text-dim)', fontSize: 'var(--fs-sm)' }}>{t('pos.serve')}</span>
      )}
      {!voided && line.status !== 'SERVED' && (
        <Button onClick={onServe} disabled={!canServe} style={{ minHeight: 32, padding: '0 var(--sp-2)' }}>
          {t('pos.serve')}
        </Button>
      )}
      {!voided && (
        // Disabled with a reason rather than hidden: a server needs to know the action
        // exists and that a manager can do it, not wonder whether the app is broken.
        <Button
          variant="danger"
          onClick={onVoid}
          disabled={!canVoid}
          disabledReason={canVoid ? undefined : t('pos.voidNeedsPermission')}
          style={{ minHeight: 32, padding: '0 var(--sp-2)' }}
        >
          {t('pos.void')}
        </Button>
      )}
    </div>
  )
}

/**
 * The modifier sheet.
 *
 * A group with `minSelect` unmet blocks the add, because a "burger" with no doneness is
 * not an order the kitchen can cook — better to stop it here than to have it sent back.
 */
function ModifierSheet({
  item,
  onCancel,
  onAdd,
  busy,
}: {
  item: MenuItem
  onCancel: () => void
  onAdd: (line: unknown) => void
  busy: boolean
}) {
  const { t } = useTranslation()
  const [chosen, setChosen] = useState<Record<string, string[]>>({})
  const [quantity, setQuantity] = useState(1)
  const [note, setNote] = useState('')
  const [courseNo, setCourseNo] = useState(1)

  // The item carries its own groups, resolved by the server for the moment asked about, so
  // there is no second lookup that could disagree with the price already shown.
  const relevant = item.modifierGroups
  const unmet = relevant.filter((group) => (chosen[group.id!.value]?.length ?? 0) < group.minSelect)

  const toggle = (group: ModifierGroup, optionId: string) => {
    const groupId = group.id!.value
    const current = chosen[groupId] ?? []
    const next = current.includes(optionId)
      ? current.filter((id) => id !== optionId)
      : group.maxSelect === 1
        ? [optionId]
        : [...current, optionId].slice(0, group.maxSelect || undefined)
    setChosen({ ...chosen, [groupId]: next })
  }

  return (
    <Sheet label={item.name}>
      <h2 style={{ marginTop: 0 }}>{item.name}</h2>

      {relevant.map((group) => (
        <fieldset key={group.id?.value} style={{ border: 'none', padding: 0, marginBottom: 'var(--sp-3)' }}>
          <legend style={{ fontSize: 'var(--fs-sm)', color: 'var(--c-text-dim)' }}>
            {group.name}
            {group.minSelect > 0 && ` · ${t('pos.chooseAtLeast', { count: group.minSelect })}`}
            {group.maxSelect > 0 && ` · ${t('pos.chooseAtMost', { count: group.maxSelect })}`}
          </legend>
          <div style={{ display: 'flex', flexWrap: 'wrap', gap: 'var(--sp-2)' }}>
            {group.options.map((option) => {
              const active = (chosen[group.id!.value] ?? []).includes(option.id!.value)
              return (
                <Button
                  key={option.id?.value}
                  variant={active ? 'primary' : 'ghost'}
                  aria-pressed={active}
                  onClick={() => toggle(group, option.id!.value)}
                >
                  {option.name}
                  {option.priceDelta && Number(option.priceDelta.amountMinor) !== 0 && (
                    <span style={{ marginLeft: 'var(--sp-1)' }}>{formatMoney(option.priceDelta)}</span>
                  )}
                </Button>
              )
            })}
          </div>
        </fieldset>
      ))}

      <div style={{ display: 'flex', gap: 'var(--sp-3)' }}>
        <Field label={t('pos.quantity')}>
          <input type="number" min={1} value={quantity} onChange={(e) => setQuantity(+e.target.value)} style={inputStyle} />
        </Field>
        <Field label={t('pos.courseLabel')}>
          <input type="number" min={1} value={courseNo} onChange={(e) => setCourseNo(+e.target.value)} style={inputStyle} />
        </Field>
      </div>
      <Field label={t('booking.note')}>
        <input value={note} onChange={(e) => setNote(e.target.value)} style={inputStyle} />
      </Field>

      <div style={{ display: 'flex', gap: 'var(--sp-2)', justifyContent: 'flex-end' }}>
        <Button onClick={onCancel}>{t('app.cancel')}</Button>
        <Button
          variant="primary"
          disabled={busy}
          disabledReason={unmet.length > 0 ? t('pos.chooseAtLeast', { count: unmet[0]!.minSelect }) : undefined}
          onClick={() =>
            onAdd({
              menuItemId: { value: item.id!.value },
              quantity: String(quantity),
              courseNo,
              note,
              modifierOptionIds: Object.values(chosen).flat().map((value) => ({ value })),
            })
          }
        >
          {t('pos.add')}
        </Button>
      </div>
    </Sheet>
  )
}

function VoidSheet({
  line,
  onCancel,
  onConfirm,
  busy,
}: {
  line: OrderLine
  onCancel: () => void
  onConfirm: (reason: string) => void
  busy: boolean
}) {
  const { t } = useTranslation()
  const [reason, setReason] = useState('')

  return (
    <Sheet label={t('pos.void')}>
      <h2 style={{ marginTop: 0 }}>
        {t('pos.void')}: {line.itemName}
      </h2>
      <Field label={t('pos.voidReason')}>
        <input value={reason} onChange={(e) => setReason(e.target.value)} style={inputStyle} autoFocus />
      </Field>
      <div style={{ display: 'flex', gap: 'var(--sp-2)', justifyContent: 'flex-end' }}>
        <Button onClick={onCancel}>{t('app.cancel')}</Button>
        <Button variant="danger" disabled={busy || reason.trim().length === 0} onClick={() => onConfirm(reason)}>
          {t('app.confirm')}
        </Button>
      </div>
    </Sheet>
  )
}
