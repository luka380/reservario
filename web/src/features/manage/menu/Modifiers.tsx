import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { menus } from '@/api/menu'
import { Button, Empty, ErrorNotice, Field, NumberInput, Panel, Sheet } from '@/components/ui'
import { amountText, formatMoney, minorOf, money, parseAmount } from '@/lib/format'
import { useAction, useHere } from '@/routes/here'
import type { ModifierGroup } from '@/api/gen/reservario/ordering/v1/menu_service_pb.js'
import { MENU } from './shared'

/** Choices a dish is ordered with, such as how well it is done or what goes on the side. */
export function Modifiers({ groups }: { groups: ModifierGroup[] }) {
  const { t } = useTranslation()
  const [open, setOpen] = useState<ModifierGroup | 'new' | null>(null)
  return (
    <Panel
      title={t('menu.modifiers')}
      actions={
        <Button small variant="primary" onClick={() => setOpen('new')}>
          {t('menu.addGroup')}
        </Button>
      }
    >
      <p className="dim">{t('menu.modifiersHint')}</p>
      {groups.length === 0 && <Empty title={t('menu.noGroups')} />}
      <ul className="list">
        {groups.map((group) => (
          <li key={group.id?.value} className="row row--between row--top">
            <div className="grow">
              <strong>{group.name}</strong> <span className="dim small">{t('menu.choose', { min: group.minSelect, max: group.maxSelect })}</span>
              <div className="small dim">
                {group.options
                  .map((option) => option.name + (minorOf(option.priceDelta) > 0 ? ` (+${formatMoney(option.priceDelta)})` : ''))
                  .join(', ')}
              </div>
            </div>
            <Button small onClick={() => setOpen(group)}>
              {t('app.edit')}
            </Button>
          </li>
        ))}
      </ul>
      {open && <GroupSheet group={open === 'new' ? null : open} onClose={() => setOpen(null)} />}
    </Panel>
  )
}

function GroupSheet({ group, onClose }: { group: ModifierGroup | null; onClose: () => void }) {
  const { t } = useTranslation()
  const { id, currency } = useHere()
  const [form, setForm] = useState({ name: group?.name ?? '', min: group?.minSelect ?? 0, max: group?.maxSelect ?? 1 })
  const [options, setOptions] = useState(
    () => group?.options.map((option) => ({ id: option.id, name: option.name, price: amountText(option.priceDelta) })) ?? [{ id: undefined, name: '', price: '' }],
  )
  const change = (index: number, part: { name?: string; price?: string }) => setOptions(options.map((option, i) => (i === index ? { ...option, ...part } : option)))
  const amountOf = (price: string) => (price.trim() === '' ? 0 : parseAmount(price))
  const valid = options.length > 0 && options.every((option) => option.name.trim() !== '' && amountOf(option.price) !== null)

  const save = useAction(
    () =>
      menus.saveModifierGroup(id, {
        id: group?.id,
        name: form.name.trim(),
        minSelect: form.min,
        maxSelect: form.max,
        options: options.map((option, displayOrder) => ({
          id: option.id,
          name: option.name.trim(),
          priceDelta: money(amountOf(option.price) ?? 0, currency),
          displayOrder,
        })),
      }),
    { stale: MENU, onDone: onClose },
  )
  const retire = useAction(() => menus.retireModifierGroup(id, group!.id!.value), { stale: MENU, onDone: onClose })

  return (
    <Sheet title={t(group ? 'menu.editGroup' : 'menu.addGroup')} onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          save.mutate()
        }}
      >
        <Field label={t('menu.groupName')}>
          <input className="input" required maxLength={80} value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} />
        </Field>
        <div className="pair">
          <Field label={t('menu.least')} hint={t('menu.leastHint')}>
            <NumberInput min={0} max={options.length} value={form.min} onChange={(value) => setForm({ ...form, min: value })} />
          </Field>
          <Field label={t('menu.most')}>
            <NumberInput min={Math.max(1, form.min)} value={form.max} onChange={(value) => setForm({ ...form, max: value })} />
          </Field>
        </div>
        <fieldset>
          <legend>{t('menu.options')}</legend>
          <div className="stack">
            {options.map((option, index) => (
              <div key={index} className="row row--nowrap">
                <input className="input" required maxLength={80} aria-label={t('menu.optionName')} placeholder={t('menu.optionName')} value={option.name} onChange={(e) => change(index, { name: e.target.value })} />
                <input className="input input--short" inputMode="decimal" aria-label={t('menu.surcharge', { currency })} placeholder={t('menu.surcharge', { currency })} value={option.price} onChange={(e) => change(index, { price: e.target.value })} />
                <Button small aria-label={t('app.remove')} disabled={options.length === 1} onClick={() => setOptions(options.filter((_, i) => i !== index))}>
                  ×
                </Button>
              </div>
            ))}
            <div>
              <Button small onClick={() => setOptions([...options, { id: undefined, name: '', price: '' }])}>
                {t('menu.addOption')}
              </Button>
            </div>
          </div>
        </fieldset>
        <ErrorNotice error={save.error ?? retire.error} />
        <div className="row row--between">
          {group ? (
            <Button variant="danger" disabled={retire.isPending} onClick={() => retire.mutate()}>
              {t('menu.retireGroup')}
            </Button>
          ) : (
            <span />
          )}
          <div className="row">
            <Button onClick={onClose}>{t('app.cancel')}</Button>
            <Button type="submit" variant="primary" disabled={save.isPending || !valid}>
              {t('app.save')}
            </Button>
          </div>
        </div>
      </form>
    </Sheet>
  )
}
