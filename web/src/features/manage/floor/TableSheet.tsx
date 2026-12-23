import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { floorPlans } from '@/api/restaurants'
import { uuid } from '@/api/request'
import { Button, Check, Confirm, ErrorNotice, Field, NumberInput, Sheet } from '@/components/ui'
import { useAction, useHere } from '@/routes/here'
import type { FloorPlan, Table } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'
import { freePlace, nextLabel, SHAPES } from './tableForm'

const STALE = ['floor-plan', 'day-grid', 'timeline']

export function TableSheet({ table, plan, onClose }: { table: Table | null; plan: FloorPlan; onClose: () => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const others = plan.tables.filter((other) => other.status !== 'RETIRED')
  const like = others.at(-1)
  const [form, setForm] = useState(() => ({
    label: table?.label ?? nextLabel(others.map((other) => other.label)),
    areaId: (table ?? like)?.areaId?.value ?? plan.areas[0]?.id?.value ?? '',
    seatsMin: table?.seatsMin ?? 2,
    seatsMax: table?.seatsMax ?? 4,
    shape: table?.shape ?? 'RECTANGLE',
    rotation: table?.rotation ?? 0,
    combinable: table?.combinable ?? true,
    divisible: table?.divisible ?? false,
  }))
  const [reason, setReason] = useState('')
  const [retiring, setRetiring] = useState(false)
  const place = table ?? freePlace(others)
  const off = table?.status === 'OUT_OF_SERVICE'

  const save = useAction(
    (_another: boolean) =>
      floorPlans.saveTable(id, {
        ...form,
        id: table?.id,
        areaId: form.areaId ? uuid(form.areaId) : undefined,
        label: form.label.trim(),
        posX: place.posX,
        posY: place.posY,
        width: place.width,
        height: place.height,
      }),
    {
      stale: STALE,
      onDone: (saved, another) => {
        if (another) setForm({ ...form, label: nextLabel([...others.map((other) => other.label), saved.label]) })
        else onClose()
      },
    },
  )
  const setStatus = useAction(() => floorPlans.setTableStatus(id, table!.id!.value, off ? 'ACTIVE' : 'OUT_OF_SERVICE', reason.trim()), {
    stale: STALE,
    onDone: onClose,
  })
  const retire = useAction(() => floorPlans.retireTable(id, table!.id!.value), { stale: STALE, onDone: onClose })

  return (
    <Sheet title={table ? t('plan.editTable', { label: table.label }) : t('plan.addTable')} onClose={onClose}>
      <form
        className="stack"
        onSubmit={(event) => {
          event.preventDefault()
          save.mutate(false)
        }}
      >
        <div className="pair">
          <Field label={t('plan.label')}>
            <input className="input" required maxLength={30} value={form.label} onChange={(e) => setForm({ ...form, label: e.target.value })} />
          </Field>
          <Field label={t('plan.area')}>
            <select className="input" value={form.areaId} onChange={(e) => setForm({ ...form, areaId: e.target.value })}>
              <option value="">{t('floor.noArea')}</option>
              {plan.areas.map((area) => (
                <option key={area.id?.value} value={area.id?.value}>
                  {area.name}
                </option>
              ))}
            </select>
          </Field>
        </div>
        <div className="pair">
          <Field label={t('plan.seatsMin')}>
            <NumberInput required min={1} max={form.seatsMax || 100} value={form.seatsMin} onChange={(value) => setForm({ ...form, seatsMin: value })} />
          </Field>
          <Field label={t('plan.seatsMax')}>
            <NumberInput required min={form.seatsMin || 1} max={100} value={form.seatsMax} onChange={(value) => setForm({ ...form, seatsMax: value })} />
          </Field>
        </div>
        <div className="pair">
          <Field label={t('plan.shape')}>
            <select className="input" value={form.shape} onChange={(e) => setForm({ ...form, shape: e.target.value })}>
              {SHAPES.map((shape) => (
                <option key={shape} value={shape}>
                  {t(`plan.shapes.${shape}`)}
                </option>
              ))}
            </select>
          </Field>
          <Field label={t('plan.rotation')}>
            <NumberInput min={-360} max={360} step={15} value={form.rotation} onChange={(value) => setForm({ ...form, rotation: value })} />
          </Field>
        </div>
        <div className="checks">
          <Check label={t('plan.combinable')} checked={form.combinable} onChange={(combinable) => setForm({ ...form, combinable })} />
          <Check label={t('plan.divisible')} checked={form.divisible} onChange={(divisible) => setForm({ ...form, divisible })} />
        </div>
        <ErrorNotice error={save.error} />
        <div className="row row--end">
          <Button onClick={onClose}>{t('app.cancel')}</Button>
          {!table && (
            <Button disabled={save.isPending || !form.label.trim()} onClick={() => save.mutate(true)}>
              {t('plan.saveAndNext')}
            </Button>
          )}
          <Button type="submit" variant="primary" disabled={save.isPending}>
            {t('app.save')}
          </Button>
        </div>
      </form>

      {table && (
        <section className="stack">
          <h3>{t(off ? 'plan.offNow' : 'plan.takeOff')}</h3>
          {!off && (
            <Field label={t('plan.offReason')}>
              <input className="input" maxLength={200} value={reason} onChange={(e) => setReason(e.target.value)} />
            </Field>
          )}
          <ErrorNotice error={setStatus.error} />
          <div className="row">
            <Button disabled={setStatus.isPending} onClick={() => setStatus.mutate()}>
              {t(off ? 'plan.bringBack' : 'plan.takeOff')}
            </Button>
            <Button variant="danger" onClick={() => setRetiring(true)}>
              {t('plan.retireTable')}
            </Button>
          </div>
        </section>
      )}
      {retiring && table && (
        <Confirm
          title={`${t('plan.retireTable')}: ${table.label}`}
          confirm={t('plan.retireTable')}
          busy={retire.isPending}
          error={retire.error}
          onConfirm={() => retire.mutate()}
          onClose={() => setRetiring(false)}
        >
          <p className="flush">{t('plan.retireHint')}</p>
        </Confirm>
      )}
    </Sheet>
  )
}
