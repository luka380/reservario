import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { floorPlans } from '@/api/restaurants'
import { Button, Empty, Loaded, Page, Panel } from '@/components/ui'
import { useHere } from '@/routes/here'
import type { FloorPlan, Table } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'
import { Areas } from './Areas'
import { Canvas } from './Canvas'
import { Combinations } from './Combinations'
import { TableSheet } from './TableSheet'

export default function FloorPlanEditor() {
  const { t } = useTranslation()
  const { id } = useHere()
  const plan = useQuery({ queryKey: ['floor-plan', id], queryFn: () => floorPlans.get(id) })
  return (
    <Page title={t('pages.floorPlan')} subtitle={t('plan.subtitle')} width="wide">
      <Loaded query={plan}>{(found) => <Editor plan={found} />}</Loaded>
    </Page>
  )
}

function Editor({ plan }: { plan: FloorPlan }) {
  const { t } = useTranslation()
  const [open, setOpen] = useState<Table | 'new' | null>(null)
  const tables = plan.tables.filter((table) => table.status !== 'RETIRED')
  const seats = tables.reduce((sum, table) => sum + table.seatsMax, 0)

  return (
    <>
      <Areas areas={plan.areas} tables={tables} />
      <Panel
        title={t('plan.tables')}
        actions={
          <>
            <span className="dim">{t('plan.totals', { tables: tables.length, seats })}</span>
            <Button variant="primary" onClick={() => setOpen('new')}>
              {t('plan.addTable')}
            </Button>
          </>
        }
      >
        {tables.length === 0 ? (
          <Empty title={t('plan.noTables')} hint={t('plan.noTablesHint')} />
        ) : (
          <div className="stack">
            <p className="dim small flush">{t('plan.dragHint')}</p>
            <Canvas tables={tables} onOpen={setOpen} />
          </div>
        )}
      </Panel>
      <Combinations plan={plan} />
      {open && <TableSheet table={open === 'new' ? null : open} plan={plan} onClose={() => setOpen(null)} />}
    </>
  )
}
