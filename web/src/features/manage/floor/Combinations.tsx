import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { floorPlans } from '@/api/restaurants'
import { uuids } from '@/api/request'
import { Badge, Button, Check, ErrorNotice, Field, NumberInput, Panel, Sheet } from '@/components/ui'
import { unitLabel } from '@/features/staff/floorModel'
import { useAction, useHere } from '@/routes/here'
import type { Combination, FloorPlan } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'

const STALE = ['floor-plan', 'timeline']

interface Unit {
  id: string
  label: string
  seats: number
}

const unitsOf = (plan: FloorPlan): Unit[] =>
  plan.tables
    .filter((table) => table.status !== 'RETIRED' && table.combinable)
    .flatMap((table) =>
      table.units
        .filter((unit) => unit.status === 'ACTIVE')
        .map((unit) => ({ id: unit.id!.value, label: unitLabel(table, unit.id!.value), seats: unit.seats })),
    )

/** Tables that may be pushed together, so that larger parties can book them online. */
export function Combinations({ plan }: { plan: FloorPlan }) {
  const { t } = useTranslation()
  const [open, setOpen] = useState<Combination | 'new' | null>(null)
  const units = unitsOf(plan)
  const labels = new Map(units.map((unit) => [unit.id, unit.label]))
  const active = plan.combinations.filter((combination) => combination.status !== 'RETIRED')

  return (
    <Panel
      title={t('plan.combinations')}
      actions={
        <Button small disabledReason={units.length < 2 && t('plan.twoTablesFirst')} onClick={() => setOpen('new')}>
          {t('plan.addCombination')}
        </Button>
      }
    >
      <p className="dim">{t('plan.combinationsHint')}</p>
      <ul className="list list--tight">
        {active.map((combination) => (
          <li key={combination.id?.value} className="row row--between">
            <span>
              <strong>{combination.label}</strong>{' '}
              <span className="dim">
                {combination.tableUnitIds.map((unit) => labels.get(unit.value) ?? '—').join(' + ')} · {combination.seatsMin}–{combination.seatsMax}
              </span>{' '}
              {!combination.autoAssignable && <Badge>{t('plan.byHandOnly')}</Badge>}
            </span>
            <Button small onClick={() => setOpen(combination)}>
              {t('app.edit')}
            </Button>
          </li>
        ))}
      </ul>
      {open && <CombinationSheet combination={open === 'new' ? null : open} units={units} onClose={() => setOpen(null)} />}
    </Panel>
  )
}

function CombinationSheet({ combination, units, onClose }: { combination: Combination | null; units: Unit[]; onClose: () => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const [chosen, setChosen] = useState(() => combination?.tableUnitIds.map((unit) => unit.value) ?? [])
  const [form, setForm] = useState({
    label: combination?.label ?? '',
    seatsMin: combination?.seatsMin ?? 0,
    seatsMax: combination?.seatsMax ?? 0,
    autoAssignable: combination?.autoAssignable ?? true,
  })
  const picked = units.filter((unit) => chosen.includes(unit.id))
  const seats = picked.reduce((sum, unit) => sum + unit.seats, 0)
  // Suggested from the tables until somebody types something else.
  const label = form.label || picked.map((unit) => unit.label).join('+')
  const seatsMax = form.seatsMax || seats
  const seatsMin = form.seatsMin || Math.max(1, Math.max(0, ...picked.map((unit) => unit.seats)) + 1)

  const save = useAction(
    () =>
      floorPlans.saveCombination(id, {
        id: combination?.id,
        label: label.trim(),
        seatsMin,
        seatsMax,
        autoAssignable: form.autoAssignable,
        tableUnitIds: uuids(chosen),
      }),
    { stale: STALE, onDone: onClose },
  )
  const retire = useAction(() => floorPlans.retireCombination(id, combination!.id!.value), { stale: STALE, onDone: onClose })

  return (
    <Sheet title={t(combination ? 'plan.editCombination' : 'plan.addCombination')} onClose={onClose}>
      <form
        className="stack"
        onSubmit={(event) => {
          event.preventDefault()
          save.mutate()
        }}
      >
        <fieldset>
          <legend>{t('plan.whichTables')}</legend>
          <div className="slots">
            {units.map((unit) => (
              <Button
                key={unit.id}
                aria-pressed={chosen.includes(unit.id)}
                onClick={() => setChosen(chosen.includes(unit.id) ? chosen.filter((other) => other !== unit.id) : [...chosen, unit.id])}
              >
                {unit.label}
                <span className="small">{t('floor.seatsShort', { count: unit.seats })}</span>
              </Button>
            ))}
          </div>
        </fieldset>
        <Field label={t('plan.combinationName')}>
          <input className="input" required maxLength={30} value={label} onChange={(e) => setForm({ ...form, label: e.target.value })} />
        </Field>
        <div className="pair">
          <Field label={t('plan.seatsMin')}>
            <NumberInput required min={1} max={seatsMax || undefined} value={seatsMin} onChange={(value) => setForm({ ...form, seatsMin: value })} />
          </Field>
          <Field label={t('plan.seatsMax')}>
            <NumberInput required min={seatsMin} max={200} value={seatsMax} onChange={(value) => setForm({ ...form, seatsMax: value })} />
          </Field>
        </div>
        <Check label={t('plan.autoAssignable')} checked={form.autoAssignable} onChange={(autoAssignable) => setForm({ ...form, autoAssignable })} />
        <ErrorNotice error={save.error ?? retire.error} />
        <div className="row row--between">
          {combination ? (
            <Button variant="danger" disabled={retire.isPending} onClick={() => retire.mutate()}>
              {t('plan.retireCombination')}
            </Button>
          ) : (
            <span />
          )}
          <div className="row">
            <Button onClick={onClose}>{t('app.cancel')}</Button>
            <Button type="submit" variant="primary" disabled={save.isPending || chosen.length < 2}>
              {t('app.save')}
            </Button>
          </div>
        </div>
      </form>
    </Sheet>
  )
}
