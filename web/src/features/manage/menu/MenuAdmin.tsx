import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { menus } from '@/api/menu'
import { Loaded, Page, Tabs } from '@/components/ui'
import { useHere } from '@/routes/here'
import type { MenuSetup } from '@/api/gen/reservario/ordering/v1/menu_service_pb.js'
import { Dishes } from './Dishes'
import { FirstMenu } from './FirstMenu'
import { Modifiers } from './Modifiers'
import { Prices } from './Prices'
import { TaxRates } from './TaxRates'

type Tab = 'dishes' | 'prices' | 'modifiers' | 'taxes'

export default function MenuAdmin() {
  const { t } = useTranslation()
  const { id } = useHere()
  const setup = useQuery({ queryKey: ['menu-setup', id], queryFn: () => menus.setup(id) })
  return (
    <Page title={t('pages.menu')} subtitle={t('menu.subtitle')}>
      <Loaded query={setup}>{(found) => (found.menus.length === 0 ? <FirstMenu /> : <Parts setup={found} />)}</Loaded>
    </Page>
  )
}

function Parts({ setup }: { setup: MenuSetup }) {
  const { t } = useTranslation()
  const { can } = useHere()
  const [tab, setTab] = useState<Tab>('dishes')
  const prices: [Tab, string][] = can('price:manage') ? [['prices', t('menu.prices')]] : []
  return (
    <>
      <Tabs<Tab>
        label={t('pages.menu')}
        value={tab}
        onChange={setTab}
        tabs={[['dishes', t('menu.dishes')], ...prices, ['modifiers', t('menu.modifiers')], ['taxes', t('menu.taxes')]]}
      />
      {tab === 'dishes' && <Dishes setup={setup} />}
      {tab === 'prices' && <Prices setup={setup} />}
      {tab === 'modifiers' && <Modifiers groups={setup.modifierGroups} />}
      {tab === 'taxes' && <TaxRates rates={setup.taxRates} />}
    </>
  )
}
