import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { menus } from '@/api/menu'
import { Badge, Button, Check, ErrorNotice, Field, Panel, Sheet } from '@/components/ui'
import { formatQuantity, parseDecimal } from '@/lib/format'
import { useAction, useHere } from '@/routes/here'
import type { TaxRate } from '@/api/gen/reservario/ordering/v1/menu_service_pb.js'
import { MENU } from './shared'

export function TaxRates({ rates }: { rates: TaxRate[] }) {
  const { t } = useTranslation()
  const [open, setOpen] = useState<TaxRate | 'new' | null>(null)
  return (
    <Panel
      title={t('menu.taxes')}
      actions={
        <Button small variant="primary" onClick={() => setOpen('new')}>
          {t('menu.addTax')}
        </Button>
      }
    >
      <p className="dim">{t('menu.taxIncluded')}</p>
      <ul className="list list--tight">
        {rates.map((rate) => (
          <li key={rate.id?.value} className="row row--between">
            <span>
              <strong>{rate.name}</strong> <span className="num">{formatQuantity(rate.percent)}%</span>{' '}
              {rate.isDefault && <Badge tone="info">{t('menu.isDefault')}</Badge>}
            </span>
            <Button small onClick={() => setOpen(rate)}>
              {t('app.edit')}
            </Button>
          </li>
        ))}
      </ul>
      {open && <TaxSheet rate={open === 'new' ? null : open} onClose={() => setOpen(null)} />}
    </Panel>
  )
}

function TaxSheet({ rate, onClose }: { rate: TaxRate | null; onClose: () => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const [form, setForm] = useState({
    name: rate?.name ?? '',
    percent: rate ? String(Number(rate.percent)).replace('.', ',') : '',
    isDefault: rate?.isDefault ?? false,
  })
  const percent = parseDecimal(form.percent)
  const save = useAction(() => menus.saveTaxRate(id, { id: rate?.id, name: form.name.trim(), percent: percent ?? '', isDefault: form.isDefault }), {
    stale: MENU,
    onDone: onClose,
  })
  return (
    <Sheet title={t(rate ? 'menu.editTax' : 'menu.addTax')} onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          save.mutate()
        }}
      >
        <div className="pair">
          <Field label={t('menu.taxName')}>
            <input className="input" required maxLength={80} value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} />
          </Field>
          <Field label={t('menu.taxPercent')}>
            <input className="input" inputMode="decimal" required value={form.percent} onChange={(e) => setForm({ ...form, percent: e.target.value })} />
          </Field>
        </div>
        {!rate?.isDefault && <Check label={t('menu.makeDefault')} checked={form.isDefault} onChange={(isDefault) => setForm({ ...form, isDefault })} />}
        <ErrorNotice error={save.error} />
        <div className="row row--end">
          <Button onClick={onClose}>{t('app.cancel')}</Button>
          <Button type="submit" variant="primary" disabled={save.isPending || percent === null}>
            {t('app.save')}
          </Button>
        </div>
      </form>
    </Sheet>
  )
}
