import { useParams } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { menu as menuApi, restaurants } from '@/api/endpoints'
import { formatMoney } from '@/lib/format'
import { Button, ErrorNotice, Panel, Spinner } from '@/components/ui'

/**
 * The menu, including what is off tonight.
 *
 * Availability is a switch, not a delete: an item taken off for the evening has to come
 * back tomorrow with its price history intact, and a receipt from last week still has to
 * name it.
 */
export default function MenuAdmin() {
  const { slug = '' } = useParams()
  const { t } = useTranslation()
  const queryClient = useQueryClient()

  const restaurant = useQuery({ queryKey: ['restaurant', slug], queryFn: () => restaurants.get(slug) })
  const restaurantId = restaurant.data?.id?.value

  const menu = useQuery({
    queryKey: ['menu-admin', restaurantId],
    enabled: Boolean(restaurantId),
    // Managers need to see the items a guest cannot, which is what this flag is for.
    queryFn: () => menuApi.get(restaurantId!, true),
  })

  const toggle = useMutation({
    mutationFn: ({ itemId, available }: { itemId: string; available: boolean }) =>
      menuApi.setAvailability(restaurantId!, itemId, available),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['menu-admin', restaurantId] })
      void queryClient.invalidateQueries({ queryKey: ['menu', restaurantId] })
    },
  })

  if (restaurant.isPending || menu.isPending) return <Spinner />
  if (restaurant.error) return <ErrorNotice error={restaurant.error} />
  if (menu.error) return <ErrorNotice error={menu.error} />

  return (
    <div style={{ maxWidth: 820, margin: '0 auto', padding: 'var(--sp-4)', display: 'grid', gap: 'var(--sp-3)' }}>
      <h1 style={{ fontSize: 'var(--fs-xl)', margin: 0 }}>{t('menuAdmin.title')}</h1>
      {menu.data!.priceListName && (
        <p style={{ color: 'var(--c-text-dim)', margin: 0 }}>
          {t('menuAdmin.priceLists')}: {menu.data!.priceListName}
        </p>
      )}
      {toggle.error != null && <ErrorNotice error={toggle.error} />}

      {menu.data!.sections.map((section) => (
        <Panel key={section.id?.value} title={section.name}>
          {section.items.map((item) => (
            <div
              key={item.id?.value}
              style={{ display: 'flex', alignItems: 'center', gap: 'var(--sp-3)', padding: 'var(--sp-2) 0', borderTop: '1px solid var(--c-border)' }}
            >
              <span style={{ flex: 1, opacity: item.available ? 1 : 0.55 }}>
                {item.name}
                {item.allergens.length > 0 && (
                  <span style={{ color: 'var(--c-text-dim)', fontSize: 'var(--fs-sm)' }}>
                    {' '}· {t('menuAdmin.allergens')}: {item.allergens.join(', ')}
                  </span>
                )}
              </span>
              <span>{formatMoney(item.price)}</span>
              <Button
                disabled={toggle.isPending}
                onClick={() => toggle.mutate({ itemId: item.id!.value, available: !item.available })}
              >
                {item.available ? t('menuAdmin.available') : t('menuAdmin.unavailable')}
              </Button>
            </div>
          ))}
        </Panel>
      ))}
    </div>
  )
}
