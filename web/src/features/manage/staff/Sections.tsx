import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { uuids } from '@/api/request'
import { staff } from '@/api/staff'
import { Button, Empty, ErrorNotice, Field, Loaded, Panel, Sheet } from '@/components/ui'
import { useFloorPlan } from '@/features/staff/useFloor'
import { todayIn } from '@/lib/dates'
import { useAction, useHere } from '@/routes/here'
import type { ServiceSection } from '@/api/gen/reservario/restaurant/v1/staff_service_pb.js'

const STALE = ['roster']

/** Groups of tables one person looks after. */
export function Sections() {
  const { t } = useTranslation()
  const { id, timezone, can } = useHere()
  const today = todayIn(timezone)
  const roster = useQuery({ queryKey: ['roster', id, today], queryFn: () => staff.roster(id, today) })
  const tables = useFloorPlan().data?.tables ?? []
  const [open, setOpen] = useState<ServiceSection | 'new' | null>(null)
  const refused = !can('assignment:manage') && t('errors.PERMISSION_DENIED')
  const labelOf = (tableId: string) => tables.find((table) => table.id?.value === tableId)?.label

  return (
    <Panel
      title={t('staff.sections')}
      actions={
        <Button variant="primary" disabledReason={refused} onClick={() => setOpen('new')}>
          {t('staff.addSection')}
        </Button>
      }
    >
      <p className="dim">{t('staff.sectionsHint')}</p>
      <Loaded query={roster}>
        {({ sections }) =>
          sections.length === 0 ? (
            <Empty title={t('staff.noSections')} />
          ) : (
            <ul className="list">
              {sections.map((section) => (
                <li key={section.id?.value} className="row row--between">
                  <span>
                    <strong>{section.name}</strong>{' '}
                    <span className="dim">
                      {section.tableIds
                        .map((table) => labelOf(table.value))
                        .filter(Boolean)
                        .join(', ') || t('staff.noTables')}
                    </span>
                  </span>
                  <Button small disabledReason={refused} onClick={() => setOpen(section)}>
                    {t('app.edit')}
                  </Button>
                </li>
              ))}
            </ul>
          )
        }
      </Loaded>
      {open && <SectionSheet section={open === 'new' ? null : open} onClose={() => setOpen(null)} />}
    </Panel>
  )
}

function SectionSheet({ section, onClose }: { section: ServiceSection | null; onClose: () => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const tables = (useFloorPlan().data?.tables ?? []).filter((table) => table.status !== 'RETIRED')
  const [name, setName] = useState(section?.name ?? '')
  const [chosen, setChosen] = useState(() => section?.tableIds.map((table) => table.value) ?? [])
  const save = useAction(
    () =>
      staff.saveSection(id, {
        id: section?.id,
        name: name.trim(),
        color: section?.color ?? '',
        // A table retired since then is let go of, or the server would refuse the rest.
        tableIds: uuids(chosen.filter((tableId) => tables.some((table) => table.id?.value === tableId))),
      }),
    { stale: STALE, onDone: onClose },
  )
  const retire = useAction(() => staff.retireSection(id, section!.id!.value), { stale: STALE, onDone: onClose })
  return (
    <Sheet title={t(section ? 'staff.editSection' : 'staff.addSection')} onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          save.mutate()
        }}
      >
        <Field label={t('staff.sectionName')}>
          <input className="input" required maxLength={80} value={name} onChange={(e) => setName(e.target.value)} />
        </Field>
        <fieldset>
          <legend>{t('plan.tables')}</legend>
          <div className="slots">
            {tables.map((table) => {
              const tableId = table.id!.value
              const on = chosen.includes(tableId)
              return (
                <Button key={tableId} aria-pressed={on} onClick={() => setChosen(on ? chosen.filter((other) => other !== tableId) : [...chosen, tableId])}>
                  {table.label}
                </Button>
              )
            })}
          </div>
        </fieldset>
        <ErrorNotice error={save.error ?? retire.error} />
        <div className="row row--between">
          {section ? (
            <Button variant="danger" disabled={retire.isPending} onClick={() => retire.mutate()}>
              {t('staff.retireSection')}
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
