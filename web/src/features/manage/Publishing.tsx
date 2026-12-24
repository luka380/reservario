import { useTranslation } from 'react-i18next'
import { useQueryClient } from '@tanstack/react-query'
import { restaurants } from '@/api/restaurants'
import { Button, ErrorNotice } from '@/components/ui'
import { useAction, useHere } from '@/routes/here'

/** Opens the restaurant's page to guests, or takes it down for a while. */
export function Publishing({ ready = true }: { ready?: boolean }) {
  const { t } = useTranslation()
  const { restaurant, id, slug, can } = useHere()
  const queryClient = useQueryClient()
  const active = restaurant.status === 'ACTIVE'
  const change = useAction(
    () =>
      restaurants.update(id, {
        name: restaurant.name,
        bookingHorizonDays: restaurant.bookingHorizonDays,
        minPartySize: restaurant.minPartySize,
        maxPartySize: restaurant.maxPartySize,
        status: active ? 'SUSPENDED' : 'ACTIVE',
        expectedVersion: restaurant.version,
      }),
    {
      stale: ['timeline'],
      onDone: (updated) => {
        queryClient.setQueryData(['restaurant', slug], updated)
        void queryClient.invalidateQueries({ queryKey: ['my-restaurants'] })
      },
    },
  )
  if (restaurant.status === 'RETIRED') return null
  return (
    <div className="stack">
      <ErrorNotice error={change.error} />
      <div>
        <Button
          variant={active ? 'danger' : 'primary'}
          disabled={change.isPending}
          disabledReason={!can('restaurant:write') ? t('overview.ownerPublishes') : !ready && t('overview.notReady')}
          onClick={() => change.mutate()}
        >
          {t(active ? 'settings.suspend' : 'settings.publish')}
        </Button>
      </div>
      {!active && !ready && <p className="dim small flush">{t('overview.notReady')}</p>}
    </div>
  )
}
