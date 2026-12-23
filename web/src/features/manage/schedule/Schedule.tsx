import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Page, Tabs } from '@/components/ui'
import { Calendar } from './Calendar'
import { Plans } from './Plans'
import { TurnTimes } from './TurnTimes'

type Tab = 'plans' | 'calendar' | 'turns'

export default function Schedule() {
  const { t } = useTranslation()
  const [tab, setTab] = useState<Tab>('plans')
  return (
    <Page title={t('pages.schedule')} subtitle={t('hours.subtitle')}>
      <Tabs<Tab>
        label={t('pages.schedule')}
        value={tab}
        onChange={setTab}
        tabs={[
          ['plans', t('hours.rules')],
          ['calendar', t('hours.calendar')],
          ['turns', t('hours.turnTimes')],
        ]}
      />
      {tab === 'plans' && <Plans onPublished={() => setTab('calendar')} />}
      {tab === 'calendar' && <Calendar />}
      {tab === 'turns' && <TurnTimes />}
    </Page>
  )
}
