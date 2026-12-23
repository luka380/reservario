import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useQueries, useQuery } from '@tanstack/react-query'
import { menus } from '@/api/menu'
import { at } from '@/api/request'
import { Badge, Button, ErrorNotice, Field, Loaded, NumberInput, Panel, Sheet } from '@/components/ui'
import { instantAt, instantOf, isoOf, msOf, toBusinessDate, todayIn } from '@/lib/dates'
import { amountText, formatDateTime, formatDay, formatMoney, minorOf, money, parseAmount, weekdayName } from '@/lib/format'
import { useAction, useHere } from '@/routes/here'
import type { ItemPrice, MenuItem, MenuSetup, PriceList } from '@/api/gen/reservario/ordering/v1/menu_service_pb.js'
import { MENU, regularList } from './shared'

const DAYS = [0, 1, 2, 3, 4, 5, 6]

export function Prices({ setup }: { setup: MenuSetup }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const [listId, setListId] = useState(() => regularList(setup.priceLists)?.id?.value)
  const [open, setOpen] = useState<PriceList | 'new' | null>(null)
  const list = setup.priceLists.find((each) => each.id?.value === listId) ?? setup.priceLists[0]
  const all = useQueries({
    queries: setup.menus
      .filter((menu) => menu.status !== 'ARCHIVED')
      .map((menu) => ({
        queryKey: ['menu', id, 'admin', menu.id!.value],
        queryFn: () => menus.get(id, { menuId: menu.id!.value, includeUnavailable: true }),
      })),
    combine: (results) => ({
      data: results.every((result) => result.data) ? results.flatMap((result) => result.data!.sections.flatMap((section) => section.items)) : undefined,
      error: results.find((result) => result.error)?.error,
      refetch: () => results.forEach((result) => void result.refetch()),
    }),
  })

  return (
    <>
      <Panel
        title={t('menu.priceLists')}
        actions={
          <Button small onClick={() => setOpen('new')}>
            {t('menu.addList')}
          </Button>
        }
      >
        <p className="dim">{t('menu.priceListsHint')}</p>
        <ul className="list list--tight">
          {setup.priceLists.map((each) => (
            <li key={each.id?.value} className="row row--between">
              <span>
                <strong>{each.name}</strong> <span className="dim">{whenOf(each, t('menu.always'))}</span>{' '}
                {each.status !== 'ACTIVE' && <Badge tone="warn">{t('menu.status.ARCHIVED')}</Badge>}
              </span>
              <span className="row">
                <Button small aria-pressed={each === list} onClick={() => setListId(each.id!.value)}>
                  {t('menu.prices')}
                </Button>
                <Button small onClick={() => setOpen(each)}>
                  {t('app.edit')}
                </Button>
              </span>
            </li>
          ))}
        </ul>
      </Panel>
      {list && <Loaded query={all}>{(items) => <PriceTable key={list.id!.value} list={list} items={items} />}</Loaded>}
      {open && <ListSheet list={open === 'new' ? null : open} next={setup.priceLists.length * 10} onClose={() => setOpen(null)} />}
    </>
  )
}

function whenOf(list: PriceList, always: string): string {
  const days = DAYS.filter((day) => list.weekdayMask & (1 << day)).map((day) => weekdayName(day))
  const parts = [
    days.length > 0 && days.join(', '),
    list.startsAt && `${list.startsAt.slice(0, 5)}–${list.endsAt.slice(0, 5)}`,
    (list.activeFrom || list.activeTo) &&
      `${list.activeFrom ? formatDay(isoOf(list.activeFrom), 'short') : '…'} – ${list.activeTo ? formatDay(isoOf(list.activeTo), 'short') : '…'}`,
  ].filter(Boolean)
  return parts.length > 0 ? parts.join(' · ') : always
}

function PriceTable({ list, items }: { list: PriceList; items: MenuItem[] }) {
  const { t } = useTranslation()
  const { id, timezone } = useHere()
  const listId = list.id!.value
  const prices = useQuery({ queryKey: ['prices', id, listId], queryFn: () => menus.prices(id, listId) })
  const [from, setFrom] = useState('')
  return (
    <Panel title={list.name}>
      <Field label={t('menu.validFrom')} hint={t('menu.validFromHint')}>
        <input className="input input--auto" type="date" min={todayIn(timezone)} value={from} onChange={(e) => setFrom(e.target.value)} />
      </Field>
      <Loaded query={prices}>
        {({ prices: known }) => (
          <ul className="list list--tight">
            {items.map((item) => (
              <PriceRow key={item.id?.value} item={item} listId={listId} from={from} known={known.filter((price) => price.menuItemId?.value === item.id?.value)} />
            ))}
          </ul>
        )}
      </Loaded>
    </Panel>
  )
}

function PriceRow({ item, listId, from, known }: { item: MenuItem; listId: string; from: string; known: ItemPrice[] }) {
  const { t } = useTranslation()
  const { id, currency, timezone } = useHere()
  const [now] = useState(() => Date.now())
  const current = known.filter((price) => msOf(price.validFrom) <= now).sort((a, b) => msOf(b.validFrom) - msOf(a.validFrom))[0]
  const coming = known.filter((price) => msOf(price.validFrom) > now)
  const [text, setText] = useState<string | null>(null)
  const shown = text ?? amountText(current?.amount)
  const amount = parseAmount(shown)
  const changed = text !== null && amount !== null && (from !== '' || !current || amount !== minorOf(current.amount))

  const save = useAction(
    () =>
      menus.setPrice(id, {
        menuItemId: item.id,
        priceListId: { value: listId },
        amount: money(amount ?? 0, currency),
        validFrom: from && from > todayIn(timezone) ? at(instantAt(from, '00:00', timezone)) : undefined,
      }),
    { stale: MENU, onDone: () => setText(null) },
  )
  return (
    <li>
      <form
        className="row row--between"
        onSubmit={(event) => {
          event.preventDefault()
          save.mutate()
        }}
      >
        <span className="grow">
          {item.name}
          {coming.map((price) => (
            <span key={String(price.validFrom?.seconds)} className="small dim">
              {' '}
              · {t('menu.coming', { price: formatMoney(price.amount), when: formatDateTime(instantOf(price.validFrom), timezone) })}
            </span>
          ))}
        </span>
        <span className="row">
          <input
            className="input input--short"
            inputMode="decimal"
            aria-label={t('menu.priceOf', { name: item.name })}
            placeholder={t('till.noPrice')}
            value={shown}
            onChange={(e) => setText(e.target.value)}
          />
          <Button small type="submit" variant="primary" disabled={!changed || save.isPending}>
            {t('app.save')}
          </Button>
        </span>
      </form>
      <ErrorNotice error={save.error} />
    </li>
  )
}

function ListSheet({ list, next, onClose }: { list: PriceList | null; next: number; onClose: () => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const [form, setForm] = useState({
    name: list?.name ?? '',
    priority: list?.priority ?? next,
    status: list?.status ?? 'ACTIVE',
    mask: list?.weekdayMask ?? 0,
    from: isoOf(list?.activeFrom),
    to: isoOf(list?.activeTo),
    startsAt: list?.startsAt.slice(0, 5) ?? '',
    endsAt: list?.endsAt.slice(0, 5) ?? '',
  })
  const save = useAction(
    () =>
      menus.savePriceList(id, {
        id: list?.id,
        name: form.name.trim(),
        priority: form.priority,
        status: form.status,
        weekdayMask: form.mask,
        activeFrom: form.from ? toBusinessDate(form.from) : undefined,
        activeTo: form.to ? toBusinessDate(form.to) : undefined,
        startsAt: form.startsAt,
        endsAt: form.endsAt,
      }),
    { stale: MENU, onDone: onClose },
  )
  return (
    <Sheet title={t(list ? 'menu.editList' : 'menu.addList')} onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          save.mutate()
        }}
      >
        <Field label={t('menu.listName')}>
          <input className="input" required maxLength={80} value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} />
        </Field>
        <fieldset>
          <legend>{t('menu.listDays')}</legend>
          <div className="row">
            {DAYS.map((day) => (
              <Button
                key={day}
                small
                aria-label={weekdayName(day, 'long')}
                aria-pressed={(form.mask & (1 << day)) !== 0}
                onClick={() => setForm({ ...form, mask: form.mask ^ (1 << day) })}
              >
                {weekdayName(day)}
              </Button>
            ))}
          </div>
          <span className="field__hint">{t('menu.listDaysHint')}</span>
        </fieldset>
        <div className="pair">
          <Field label={t('app.fromTime')}>
            <input className="input" type="time" value={form.startsAt} onChange={(e) => setForm({ ...form, startsAt: e.target.value })} />
          </Field>
          <Field label={t('app.toTime')}>
            <input className="input" type="time" value={form.endsAt} onChange={(e) => setForm({ ...form, endsAt: e.target.value })} />
          </Field>
        </div>
        <div className="pair">
          <Field label={t('app.fromDate')}>
            <input className="input" type="date" value={form.from} onChange={(e) => setForm({ ...form, from: e.target.value })} />
          </Field>
          <Field label={t('app.toDate')}>
            <input className="input" type="date" min={form.from} value={form.to} onChange={(e) => setForm({ ...form, to: e.target.value })} />
          </Field>
        </div>
        <div className="pair">
          <Field label={t('hours.priorityLabel')} hint={t('menu.priorityHint')}>
            <NumberInput value={form.priority} onChange={(value) => setForm({ ...form, priority: value })} />
          </Field>
          <Field label={t('bookings.status')}>
            <select className="input" value={form.status} onChange={(e) => setForm({ ...form, status: e.target.value })}>
              <option value="ACTIVE">{t('menu.status.ACTIVE')}</option>
              <option value="ARCHIVED">{t('menu.status.ARCHIVED')}</option>
            </select>
          </Field>
        </div>
        <ErrorNotice error={save.error} />
        <div className="row row--end">
          <Button onClick={onClose}>{t('app.cancel')}</Button>
          <Button type="submit" variant="primary" disabled={save.isPending}>
            {t('app.save')}
          </Button>
        </div>
      </form>
    </Sheet>
  )
}
