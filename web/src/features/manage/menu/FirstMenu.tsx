import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { menus } from '@/api/menu'
import { Button, ErrorNotice, Field, Panel } from '@/components/ui'
import { parseDecimal } from '@/lib/format'
import { useAction, useHere } from '@/routes/here'
import { MENU } from './shared'

/** The three things a dish cannot be sold without: a menu, a price list and a tax rate. */
export function FirstMenu() {
  const { t } = useTranslation()
  const { id } = useHere()
  const [form, setForm] = useState({ menu: t('menu.firstMenu'), list: t('menu.firstList'), tax: t('menu.firstTax'), percent: '20' })
  const percent = parseDecimal(form.percent)
  // The menu comes last: until it is there this form is shown again, and saying the same
  // names twice changes nothing.
  const create = useAction(
    async () => {
      await menus.saveTaxRate(id, { name: form.tax.trim(), percent: percent ?? '', isDefault: true })
      await menus.savePriceList(id, { name: form.list.trim(), status: 'ACTIVE' })
      await menus.saveMenu(id, { name: form.menu.trim(), status: 'ACTIVE' })
    },
    { stale: MENU },
  )
  return (
    <Panel title={t('menu.startTitle')}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          create.mutate()
        }}
      >
        <p className="dim">{t('menu.startHint')}</p>
        <div className="pair">
          <Field label={t('menu.menuName')}>
            <input className="input" required maxLength={80} value={form.menu} onChange={(e) => setForm({ ...form, menu: e.target.value })} />
          </Field>
          <Field label={t('menu.listName')}>
            <input className="input" required maxLength={80} value={form.list} onChange={(e) => setForm({ ...form, list: e.target.value })} />
          </Field>
        </div>
        <div className="pair">
          <Field label={t('menu.taxName')}>
            <input className="input" required maxLength={80} value={form.tax} onChange={(e) => setForm({ ...form, tax: e.target.value })} />
          </Field>
          <Field label={t('menu.taxPercent')} hint={t('menu.taxIncluded')}>
            <input className="input" inputMode="decimal" required value={form.percent} onChange={(e) => setForm({ ...form, percent: e.target.value })} />
          </Field>
        </div>
        <ErrorNotice error={create.error} />
        <Button type="submit" variant="primary" disabled={create.isPending || percent === null}>
          {t('menu.start')}
        </Button>
      </form>
    </Panel>
  )
}
