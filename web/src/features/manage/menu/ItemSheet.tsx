import { useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { menus } from '@/api/menu'
import { uuid, uuids } from '@/api/request'
import { Button, Check, Confirm, ErrorNotice, Field, NumberInput, Sheet } from '@/components/ui'
import { amountText, formatQuantity, money, parseAmount } from '@/lib/format'
import { useAction, useHere } from '@/routes/here'
import type { MenuItem, MenuSection, MenuSetup } from '@/api/gen/reservario/ordering/v1/menu_service_pb.js'
import { MENU, STATIONS } from './stale'

const words = (text: string) =>
  text
    .split(',')
    .map((word) => word.trim())
    .filter(Boolean)

interface Props {
  setup: MenuSetup
  sections: MenuSection[]
  section: MenuSection
  item: MenuItem | null
  onClose: () => void
}

export function ItemSheet({ setup, sections, section, item, onClose }: Props) {
  const { t } = useTranslation()
  const { id, currency, can } = useHere()
  const [form, setForm] = useState(() => ({
    name: item?.name ?? '',
    description: item?.description ?? '',
    sku: item?.sku ?? '',
    sectionId: section.id!.value,
    station: item?.prepStation ?? 'KITCHEN',
    taxRateId: item?.taxRateId?.value ?? '',
    allergens: item?.allergens.join(', ') ?? '',
    tags: item?.tags.join(', ') ?? '',
    displayOrder: item?.displayOrder ?? section.items.length,
    groups: item?.modifierGroups.map((group) => group.id!.value) ?? [],
    price: '',
  }))
  const [retiring, setRetiring] = useState(false)
  // The everyday list, which the others only override now and then.
  const list = setup.priceLists.filter((each) => each.status === 'ACTIVE').sort((a, b) => a.priority - b.priority)[0]
  const mayPrice = can('price:manage') && list !== undefined
  const price = parseAmount(form.price)
  const askPrice = mayPrice && !item

  // A dish whose price then fails to save must not be added again by the next try.
  const savedId = useRef(item?.id?.value)
  const save = useAction(
    async () => {
      const saved = await menus.saveItem(id, {
        id: savedId.current ? uuid(savedId.current) : undefined,
        sectionId: uuid(form.sectionId),
        sku: form.sku.trim(),
        name: form.name.trim(),
        description: form.description.trim(),
        taxRateId: form.taxRateId ? uuid(form.taxRateId) : undefined,
        allergens: words(form.allergens),
        tags: words(form.tags),
        prepStation: form.station,
        displayOrder: form.displayOrder,
        modifierGroupIds: uuids(form.groups),
      })
      savedId.current = saved.id!.value
      if (askPrice && price !== null) {
        await menus.setPrice(id, { menuItemId: saved.id, priceListId: list.id, amount: money(price, currency) })
      }
    },
    { stale: MENU, onDone: onClose },
  )
  const retire = useAction(() => menus.retireItem(id, item!.id!.value), { stale: MENU, onDone: onClose })

  return (
    <Sheet title={item ? item.name : t('menu.addItem')} wide onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          save.mutate()
        }}
      >
        <div className="pair">
          <Field label={t('menu.itemName')}>
            <input className="input" required maxLength={120} value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} />
          </Field>
          {askPrice ? (
            <Field label={t('menu.priceIn', { currency })} hint={list.name}>
              <input className="input" inputMode="decimal" value={form.price} onChange={(e) => setForm({ ...form, price: e.target.value })} />
            </Field>
          ) : (
            item?.price && (
              <div className="field">
                <span className="field__label">{t('menu.priceNow')}</span>
                <span className="num">
                  {amountText(item.price)} {item.price.currency}
                </span>
                <span className="field__hint">{t('menu.priceElsewhere')}</span>
              </div>
            )
          )}
        </div>
        <Field label={t('settings.description')}>
          <textarea className="input" maxLength={1000} value={form.description} onChange={(e) => setForm({ ...form, description: e.target.value })} />
        </Field>
        <div className="pair">
          <Field label={t('menu.section')}>
            <select className="input" value={form.sectionId} onChange={(e) => setForm({ ...form, sectionId: e.target.value })}>
              {sections.map((each) => (
                <option key={each.id?.value} value={each.id?.value}>
                  {each.name}
                </option>
              ))}
            </select>
          </Field>
          <Field label={t('menu.station')}>
            <select className="input" value={form.station} onChange={(e) => setForm({ ...form, station: e.target.value })}>
              {STATIONS.map((station) => (
                <option key={station} value={station}>
                  {t(`menu.stations.${station}`)}
                </option>
              ))}
            </select>
          </Field>
          <Field label={t('menu.tax')}>
            <select className="input" value={form.taxRateId} onChange={(e) => setForm({ ...form, taxRateId: e.target.value })}>
              <option value="">{t('menu.defaultTax')}</option>
              {setup.taxRates.map((rate) => (
                <option key={rate.id?.value} value={rate.id?.value}>
                  {rate.name} ({formatQuantity(rate.percent)}%)
                </option>
              ))}
            </select>
          </Field>
        </div>
        {setup.modifierGroups.length > 0 && (
          <fieldset>
            <legend>{t('menu.modifiers')}</legend>
            <div className="checks">
              {setup.modifierGroups.map((group) => {
                const groupId = group.id!.value
                return (
                  <Check
                    key={groupId}
                    label={group.name}
                    checked={form.groups.includes(groupId)}
                    onChange={(on) => setForm({ ...form, groups: on ? [...form.groups, groupId] : form.groups.filter((other) => other !== groupId) })}
                  />
                )
              })}
            </div>
          </fieldset>
        )}
        <details>
          <summary>{t('menu.moreDetails')}</summary>
          <div className="pair">
            <Field label={t('menu.allergens')} hint={t('menu.commas')}>
              <input className="input" value={form.allergens} onChange={(e) => setForm({ ...form, allergens: e.target.value })} />
            </Field>
            <Field label={t('menu.tags')} hint={t('menu.commas')}>
              <input className="input" value={form.tags} onChange={(e) => setForm({ ...form, tags: e.target.value })} />
            </Field>
          </div>
          <div className="pair">
            <Field label={t('menu.sku')}>
              <input className="input" maxLength={40} value={form.sku} onChange={(e) => setForm({ ...form, sku: e.target.value })} />
            </Field>
            <Field label={t('plan.order')}>
              <NumberInput value={form.displayOrder} onChange={(value) => setForm({ ...form, displayOrder: value })} />
            </Field>
          </div>
        </details>
        <ErrorNotice error={save.error} />
        <div className="row row--between">
          {item ? (
            <Button variant="danger" onClick={() => setRetiring(true)}>
              {t('menu.retireItem')}
            </Button>
          ) : (
            <span />
          )}
          <div className="row">
            <Button onClick={onClose}>{t('app.cancel')}</Button>
            <Button type="submit" variant="primary" disabled={save.isPending || (form.price !== '' && price === null)}>
              {t('app.save')}
            </Button>
          </div>
        </div>
      </form>
      {retiring && item && (
        <Confirm
          title={`${t('menu.retireItem')}: ${item.name}`}
          confirm={t('menu.retireItem')}
          busy={retire.isPending}
          error={retire.error}
          onConfirm={() => retire.mutate()}
          onClose={() => setRetiring(false)}
        >
          <p className="flush">{t('menu.retireItemHint')}</p>
        </Confirm>
      )}
    </Sheet>
  )
}
