import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Page, Tabs } from '@/components/ui'
import { People } from './People'
import { Sections } from './Sections'
import { Shifts } from './Shifts'

type Tab = 'people' | 'shifts' | 'sections'

export default function StaffAdmin() {
  const { t } = useTranslation()
  const [tab, setTab] = useState<Tab>('people')
  return (
    <Page title={t('pages.staff')} subtitle={t('staff.subtitle')}>
      <Tabs<Tab>
        label={t('pages.staff')}
        value={tab}
        onChange={setTab}
        tabs={[
          ['people', t('staff.people')],
          ['shifts', t('staff.shifts')],
          ['sections', t('staff.sections')],
        ]}
      />
      {tab === 'people' && <People />}
      {tab === 'shifts' && <Shifts />}
      {tab === 'sections' && <Sections />}
    </Page>
  )
}
