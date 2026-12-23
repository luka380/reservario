import { useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { renewToken } from '@/api/client'
import { restaurants } from '@/api/restaurants'
import { rolesAt } from '@/auth/permissions'
import { sessionSnapshot, useSession } from '@/auth/session'
import { Button, ErrorNotice, Field, Page, Panel } from '@/components/ui'
import { slugOf } from './slug'

const CURRENCIES = ['RSD', 'EUR', 'BAM', 'MKD', 'HUF', 'RON', 'BGN', 'CHF', 'GBP', 'USD']

export default function NewRestaurant() {
  const { t } = useTranslation()
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const profile = useSession((s) => s.profile)
  const [form, setForm] = useState({
    name: '',
    slug: '',
    city: '',
    addressLine: '',
    phone: '',
    email: profile?.email ?? '',
    description: '',
    timezone: Intl.DateTimeFormat().resolvedOptions().timeZone,
    currency: 'RSD',
  })
  const [ownSlug, setOwnSlug] = useState(false)
  const field = (name: keyof typeof form) => ({
    className: 'input',
    value: form[name],
    onChange: (event: React.ChangeEvent<HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement>) =>
      setForm({ ...form, [name]: event.target.value }),
  })

  const create = useMutation({
    mutationFn: async () => {
      // The address may have been confirmed in another tab since this token was issued.
      if (!sessionSnapshot().profile?.emailVerified) await renewToken()
      const created = await restaurants.create(form)
      await becomeOwner(created.id!.value)
      return created
    },
    onSuccess: (created) => {
      void queryClient.invalidateQueries({ queryKey: ['my-restaurants'] })
      void navigate(`/uprava/${created.slug}`, { replace: true })
    },
  })

  return (
    <Page width="narrow" title={t('newRestaurant.title')} subtitle={t('newRestaurant.subtitle')}>
      {profile && !profile.emailVerified && (
        <div className="notice notice--warn" role="status">
          {t('newRestaurant.verifyFirst')}
        </div>
      )}
      <Panel>
        <form
          onSubmit={(event) => {
            event.preventDefault()
            create.mutate()
          }}
        >
          <Field label={t('newRestaurant.name')}>
            <input
              className="input"
              required
              maxLength={120}
              value={form.name}
              onChange={(e) => setForm({ ...form, name: e.target.value, slug: ownSlug ? form.slug : slugOf(e.target.value) })}
            />
          </Field>
          <Field label={t('newRestaurant.address')} hint={`${window.location.origin}/r/${form.slug || '…'}`}>
            <input
              className="input"
              required
              minLength={3}
              maxLength={60}
              pattern="[a-z0-9][a-z0-9\-]+[a-z0-9]"
              title={t('newRestaurant.addressRule')}
              value={form.slug}
              onChange={(e) => {
                setOwnSlug(true)
                setForm({ ...form, slug: e.target.value.toLowerCase() })
              }}
            />
          </Field>
          <div className="pair">
            <Field label={t('settings.city')}>
              <input {...field('city')} required maxLength={120} />
            </Field>
            <Field label={t('settings.addressLine')}>
              <input {...field('addressLine')} maxLength={254} />
            </Field>
          </div>
          <div className="pair">
            <Field label={t('settings.phone')}>
              <input {...field('phone')} type="tel" maxLength={30} />
            </Field>
            <Field label={t('settings.email')}>
              <input {...field('email')} type="email" maxLength={254} />
            </Field>
          </div>
          <Field label={t('settings.description')}>
            <textarea {...field('description')} maxLength={2000} />
          </Field>
          <div className="pair">
            <Field label={t('newRestaurant.timezone')} hint={t('newRestaurant.fixed')}>
              <select {...field('timezone')}>
                {Intl.supportedValuesOf('timeZone').map((zone) => (
                  <option key={zone}>{zone}</option>
                ))}
              </select>
            </Field>
            <Field label={t('newRestaurant.currency')} hint={t('newRestaurant.fixed')}>
              <select {...field('currency')}>
                {CURRENCIES.map((currency) => (
                  <option key={currency}>{currency}</option>
                ))}
              </select>
            </Field>
          </div>
          <ErrorNotice error={create.error} />
          <Button type="submit" variant="primary" full disabled={create.isPending}>
            {t(create.isPending ? 'newRestaurant.creating' : 'newRestaurant.create')}
          </Button>
        </form>
      </Panel>
    </Page>
  )
}

const TRIES = 15

/**
 * The role follows the restaurant through an event, and only a new token carries it. This
 * takes a second or so. If it takes much longer the restaurant is there all the same, and
 * its page will say so once the role has arrived.
 */
async function becomeOwner(restaurantId: string) {
  for (let i = 0; i < TRIES; i++) {
    await new Promise((resolve) => setTimeout(resolve, 700))
    await renewToken().catch(() => undefined)
    if (rolesAt(sessionSnapshot().profile, restaurantId).includes('OWNER')) return
  }
}
