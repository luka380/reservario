import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { useActionKey } from '@/api/idempotency'
import { menus } from '@/api/menu'
import { pos } from '@/api/pos'
import { uuid, uuids } from '@/api/request'
import { Button, Empty, ErrorNotice, Field, Loaded, Panel, Sheet, Stepper } from '@/components/ui'
import { formatMoney, minorOf, money } from '@/lib/format'
import { fold } from '@/lib/text'
import { useAction, useHere } from '@/routes/here'
import type { MenuItem, ModifierGroup } from '@/api/gen/reservario/ordering/v1/menu_service_pb.js'
import { TILL } from './stale'

/** A line being put together. It becomes an order once it is sent. */
interface Draft {
  item: MenuItem
  quantity: number
  courseNo: number
  note: string
  optionIds: string[]
}

const sameDish = (a: Draft, b: Draft) =>
  a.item.id!.value === b.item.id!.value &&
  a.courseNo === b.courseNo &&
  a.note === b.note &&
  a.optionIds.join() === b.optionIds.join()

export function OrderMenu({ sessionId, onAdded }: { sessionId: string; onAdded: () => void }) {
  const { t } = useTranslation()
  const { id, can } = useHere()
  const once = useActionKey()
  const [marking, setMarking] = useState(false)
  const [text, setText] = useState('')
  const [courseNo, setCourseNo] = useState(1)
  const [drafts, setDrafts] = useState<Draft[]>([])
  const [choosing, setChoosing] = useState<{ draft: Draft; index: number | null } | null>(null)
  const menu = useQuery({ queryKey: ['menu', id, 'till'], queryFn: () => menus.get(id, { includeUnavailable: true }) })

  const add = (draft: Draft) =>
    setDrafts((before) => {
      const same = before.findIndex((other) => sameDish(other, draft))
      if (same < 0) return [...before, draft]
      return before.map((other, index) => (index === same ? { ...other, quantity: other.quantity + draft.quantity } : other))
    })
  const replace = (index: number, draft: Draft) => setDrafts((before) => before.map((other, i) => (i === index ? draft : other)))
  const remove = (index: number) => setDrafts((before) => before.filter((_, i) => i !== index))

  const send = useAction(
    () =>
      once((key) =>
        pos.addLines(
          id,
          sessionId,
          drafts.map((draft) => ({
            menuItemId: uuid(draft.item.id!.value),
            quantity: String(draft.quantity),
            courseNo: draft.courseNo,
            note: draft.note.trim(),
            modifierOptionIds: uuids(draft.optionIds),
          })),
          key,
        ),
      ),
    {
      stale: TILL,
      onDone: () => {
        setDrafts([])
        onAdded()
      },
    },
  )

  const mark = useAction((item: MenuItem) => menus.setAvailable(id, item.id!.value, !item.available), { stale: ['menu'] })

  const pick = (item: MenuItem) => {
    if (marking) return mark.mutate(item)
    const draft: Draft = { item, quantity: 1, courseNo, note: '', optionIds: [] }
    if (item.modifierGroups.length > 0) setChoosing({ draft, index: null })
    else add(draft)
  }

  return (
    <Panel
      title={t('till.menu')}
      actions={
        can('order:modify') && (
          <Button small aria-pressed={marking} onClick={() => setMarking(!marking)}>
            {t('till.markOut')}
          </Button>
        )
      }
    >
      {marking && <p className="notice notice--warn">{t('till.markOutHint')}</p>}
      <ErrorNotice error={mark.error} />
      <div className="pair">
        <Field label={t('app.search')}>
          <input className="input" type="search" value={text} onChange={(e) => setText(e.target.value)} />
        </Field>
        <div className="field">
          <span className="field__label">{t('till.course')}</span>
          <Stepper label={t('till.course')} value={courseNo} max={9} onChange={setCourseNo} />
        </div>
      </div>

      {drafts.length > 0 && (
        <section className="notice notice--ok stack" aria-label={t('till.draft')}>
          <ul className="list list--tight">
            {drafts.map((draft, index) => (
              <li key={index} className="row row--between">
                <button type="button" className="button button--quiet grow break" onClick={() => setChoosing({ draft, index })}>
                  {draft.item.name}
                  {[...optionNames(draft), draft.note].filter(Boolean).map((extra) => ` · ${extra}`)}
                  {draft.courseNo !== 1 && ` · ${t('till.courseNo', { number: draft.courseNo })}`}
                </button>
                <Stepper
                  label={draft.item.name}
                  value={draft.quantity}
                  min={0}
                  onChange={(quantity) => (quantity === 0 ? remove(index) : replace(index, { ...draft, quantity }))}
                />
              </li>
            ))}
          </ul>
          <ErrorNotice error={send.error} />
          <Button variant="primary" full disabled={send.isPending} onClick={() => send.mutate()}>
            {t('till.addToOrder', { count: drafts.reduce((sum, draft) => sum + draft.quantity, 0) })}
          </Button>
        </section>
      )}

      <Loaded query={menu}>
        {({ sections }) => {
          const wanted = fold(text.trim())
          const found = sections
            .map((section) => ({ section, items: section.items.filter((item) => fold(`${item.name} ${item.sku}`).includes(wanted)) }))
            .filter(({ items }) => items.length > 0)
          if (found.length === 0) return <Empty title={t(wanted ? 'till.noDish' : 'restaurant.noMenu')} />
          return (
            <div className="stack">
              {found.map(({ section, items }) => (
                <section key={section.id?.value} className="stack stack--tight">
                  <h3>{section.name}</h3>
                  <div className="menu-grid">
                    {items.map((item) => (
                      <Button
                        key={item.id?.value}
                        disabled={mark.isPending}
                        disabledReason={marking ? false : !item.available ? t('till.soldOut') : !item.price && t('till.noPrice')}
                        onClick={() => pick(item)}
                      >
                        <span>{item.name}</span>
                        <span className="small dim num">{item.available ? formatMoney(item.price) : t('till.soldOut')}</span>
                      </Button>
                    ))}
                  </div>
                </section>
              ))}
            </div>
          )
        }}
      </Loaded>

      {choosing && (
        <DishSheet
          draft={choosing.draft}
          onClose={() => setChoosing(null)}
          onChosen={(draft) => {
            if (choosing.index === null) add(draft)
            else replace(choosing.index, draft)
            setChoosing(null)
          }}
        />
      )}
    </Panel>
  )
}

const optionNames = (draft: Draft) =>
  draft.item.modifierGroups
    .flatMap((group) => group.options)
    .filter((option) => draft.optionIds.includes(option.id!.value))
    .map((option) => option.name)

const chosenFrom = (group: ModifierGroup, optionIds: string[]) =>
  group.options.map((option) => option.id!.value).filter((optionId) => optionIds.includes(optionId))

/** How the dish is wanted. It cannot be ordered until every required choice is made. */
function DishSheet({ draft, onClose, onChosen }: { draft: Draft; onClose: () => void; onChosen: (draft: Draft) => void }) {
  const { t } = useTranslation()
  const [form, setForm] = useState(draft)
  const { item } = form
  const unmet = item.modifierGroups.find((group) => chosenFrom(group, form.optionIds).length < group.minSelect)
  const extras = item.modifierGroups
    .flatMap((group) => group.options)
    .filter((option) => form.optionIds.includes(option.id!.value))
    .reduce((sum, option) => sum + minorOf(option.priceDelta), 0)

  const toggle = (group: ModifierGroup, optionId: string) => {
    const chosen = chosenFrom(group, form.optionIds)
    const others = form.optionIds.filter((other) => !chosen.includes(other))
    const next = chosen.includes(optionId)
      ? chosen.filter((other) => other !== optionId)
      : group.maxSelect === 1
        ? [optionId]
        : [...chosen, optionId]
    setForm({ ...form, optionIds: [...others, ...next] })
  }

  return (
    <Sheet title={item.name} onClose={onClose}>
      <form
        className="stack"
        onSubmit={(event) => {
          event.preventDefault()
          if (!unmet) onChosen(form)
        }}
      >
        {item.modifierGroups.map((group) => {
          const chosen = chosenFrom(group, form.optionIds)
          const full = group.maxSelect > 1 && chosen.length >= group.maxSelect
          return (
            <fieldset key={group.id?.value}>
              <legend>
                {[
                  group.name,
                  group.minSelect > 0 && t('till.atLeast', { count: group.minSelect }),
                  group.maxSelect > 0 && t('till.atMost', { count: group.maxSelect }),
                ]
                  .filter(Boolean)
                  .join(' · ')}
              </legend>
              <div className="slots">
                {group.options.map((option) => {
                  const optionId = option.id!.value
                  const on = chosen.includes(optionId)
                  return (
                    <Button key={optionId} aria-pressed={on} disabled={!on && full} onClick={() => toggle(group, optionId)}>
                      {option.name}
                      {minorOf(option.priceDelta) !== 0 && <span className="small num">+{formatMoney(option.priceDelta)}</span>}
                    </Button>
                  )
                })}
              </div>
            </fieldset>
          )
        })}
        <div className="row row--between">
          <span>{t('till.quantity')}</span>
          <Stepper label={t('till.quantity')} value={form.quantity} onChange={(quantity) => setForm({ ...form, quantity })} />
        </div>
        <div className="row row--between">
          <span>{t('till.course')}</span>
          <Stepper label={t('till.course')} value={form.courseNo} max={9} onChange={(courseNo) => setForm({ ...form, courseNo })} />
        </div>
        <Field label={t('till.note')} hint={t('till.noteHint')}>
          <input className="input" maxLength={200} value={form.note} onChange={(e) => setForm({ ...form, note: e.target.value })} />
        </Field>
        <Button type="submit" variant="primary" full disabledReason={unmet && t('till.chooseFirst', { group: unmet.name })}>
          {t('till.add')} · {formatMoney(money((minorOf(item.price) + extras) * form.quantity, item.price?.currency ?? ''))}
        </Button>
      </form>
    </Sheet>
  )
}
