import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { floorPlans } from '@/api/restaurants'
import { Badge, Button, Check, Empty, ErrorNotice, Field, NumberInput, Panel, Sheet } from '@/components/ui'
import { useAction, useHere } from '@/routes/here'
import type { Area, Table } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'

const STALE = ['floor-plan', 'timeline']

export function Areas({ areas, tables }: { areas: Area[]; tables: Table[] }) {
  const { t } = useTranslation()
  const [open, setOpen] = useState<Area | 'new' | null>(null)
  return (
    <Panel
      title={t('plan.areas')}
      actions={
        <Button small onClick={() => setOpen('new')}>
          {t('plan.addArea')}
        </Button>
      }
    >
      {areas.length === 0 && <Empty title={t('plan.noAreas')} hint={t('plan.noAreasHint')} />}
      <ul className="list list--tight">
        {areas.map((area) => (
          <li key={area.id?.value} className="row row--between">
            <span>
              <strong>{area.name}</strong>{' '}
              <span className="dim">{t('plan.tableCount', { count: tables.filter((table) => table.areaId?.value === area.id?.value).length })}</span>{' '}
              {!area.indoor && <Badge>{t('plan.outdoor')}</Badge>} {area.smoking && <Badge>{t('plan.smoking')}</Badge>}
            </span>
            <Button small onClick={() => setOpen(area)}>
              {t('app.edit')}
            </Button>
          </li>
        ))}
      </ul>
      {open && <AreaSheet area={open === 'new' ? null : open} order={areas.length} onClose={() => setOpen(null)} />}
    </Panel>
  )
}

function AreaSheet({ area, order, onClose }: { area: Area | null; order: number; onClose: () => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const [form, setForm] = useState({
    name: area?.name ?? '',
    displayOrder: area?.displayOrder ?? order,
    indoor: area?.indoor ?? true,
    smoking: area?.smoking ?? false,
  })
  const save = useAction(() => floorPlans.saveArea(id, { ...form, name: form.name.trim(), id: area?.id }), { stale: STALE, onDone: onClose })
  const retire = useAction(() => floorPlans.retireArea(id, area!.id!.value), { stale: STALE, onDone: onClose })
  return (
    <Sheet title={t(area ? 'plan.editArea' : 'plan.addArea')} onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          save.mutate()
        }}
      >
        <Field label={t('plan.areaName')}>
          <input className="input" required maxLength={80} value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} />
        </Field>
        <Field label={t('plan.order')} hint={t('plan.orderHint')}>
          <NumberInput value={form.displayOrder} onChange={(value) => setForm({ ...form, displayOrder: value })} />
        </Field>
        <div className="checks">
          <Check label={t('plan.indoor')} checked={form.indoor} onChange={(indoor) => setForm({ ...form, indoor })} />
          <Check label={t('plan.smoking')} checked={form.smoking} onChange={(smoking) => setForm({ ...form, smoking })} />
        </div>
        <ErrorNotice error={save.error ?? retire.error} />
        <div className="row row--between">
          {area ? (
            <Button variant="danger" disabled={retire.isPending} onClick={() => retire.mutate()}>
              {t('plan.retireArea')}
            </Button>
          ) : (
            <span />
          )}
          <div className="row">
            <Button onClick={onClose}>{t('app.cancel')}</Button>
            <Button type="submit" variant="primary" disabled={save.isPending}>
              {t('app.save')}
            </Button>
          </div>
        </div>
      </form>
    </Sheet>
  )
}
