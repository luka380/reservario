import { useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useQuery, useQueryClient } from '@tanstack/react-query'
import { pos } from '@/api/pos'
import { restaurants } from '@/api/restaurants'
import { Photo } from '@/components/Photo'
import { Badge, Button, Confirm, ErrorNotice, Field, Loaded, NumberInput, Page, Panel } from '@/components/ui'
import { formatQuantity, parseDecimal } from '@/lib/format'
import { useDraft } from '@/lib/useDraft'
import { useAction, useHere } from '@/routes/here'
import { Publishing } from './Publishing'
import { shrink } from './shrink'

const MOST_PHOTOS = 8

export default function Settings() {
  const { t } = useTranslation()
  const { restaurant, slug, can } = useHere()
  return (
    <Page title={t('pages.settings')}>
      <Panel
        title={t('settings.visibility')}
        actions={<Badge tone={restaurant.status === 'ACTIVE' ? 'ok' : 'warn'}>{t(`settings.status.${restaurant.status}`)}</Badge>}
      >
        <p>
          {t(`settings.statusHint.${restaurant.status}`)} <Link to={`/r/${slug}`}>{t('settings.guestPage')}</Link>
        </p>
        <Publishing />
      </Panel>
      <Details />
      <Photos />
      {can('price:manage') && <ServiceCharge />}
      {can('restaurant:write') && <CloseForGood />}
    </Page>
  )
}

function Details() {
  const { t } = useTranslation()
  const { restaurant, id, slug } = useHere()
  const queryClient = useQueryClient()
  const [form, setForm] = useDraft({
    name: restaurant.name,
    description: restaurant.description,
    phone: restaurant.phone,
    email: restaurant.email,
    addressLine: restaurant.addressLine,
    city: restaurant.city,
    taxNumber: restaurant.taxNumber,
    bookingHorizonDays: restaurant.bookingHorizonDays,
    minPartySize: restaurant.minPartySize,
    maxPartySize: restaurant.maxPartySize,
  })
  const text = (name: 'name' | 'description' | 'phone' | 'email' | 'addressLine' | 'city' | 'taxNumber') => ({
    className: 'input',
    value: form[name],
    onChange: (event: React.ChangeEvent<HTMLInputElement | HTMLTextAreaElement>) => setForm({ ...form, [name]: event.target.value }),
  })
  const number = (name: 'bookingHorizonDays' | 'minPartySize' | 'maxPartySize') => ({
    required: true,
    value: form[name],
    onChange: (value: number) => setForm({ ...form, [name]: value }),
  })
  const save = useAction(() => restaurants.update(id, { ...form, status: restaurant.status, expectedVersion: restaurant.version }), {
    stale: ['timeline'],
    onDone: (updated) => {
      queryClient.setQueryData(['restaurant', slug], updated)
      void queryClient.invalidateQueries({ queryKey: ['my-restaurants'] })
    },
  })
  return (
    <Panel title={t('settings.details')}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          save.mutate()
        }}
      >
        <Field label={t('newRestaurant.name')}>
          <input {...text('name')} required maxLength={120} />
        </Field>
        <Field label={t('settings.description')}>
          <textarea {...text('description')} maxLength={2000} />
        </Field>
        <div className="pair">
          <Field label={t('settings.city')}>
            <input {...text('city')} maxLength={120} />
          </Field>
          <Field label={t('settings.addressLine')}>
            <input {...text('addressLine')} maxLength={254} />
          </Field>
        </div>
        <div className="pair">
          <Field label={t('settings.phone')}>
            <input {...text('phone')} type="tel" maxLength={30} />
          </Field>
          <Field label={t('settings.email')}>
            <input {...text('email')} type="email" maxLength={254} />
          </Field>
        </div>
        <Field label={t('settings.taxNumber')} hint={t('settings.taxNumberHint')}>
          <input {...text('taxNumber')} maxLength={20} />
        </Field>
        <div className="pair">
          <Field label={t('settings.minParty')}>
            <NumberInput {...number('minPartySize')} min={1} max={form.maxPartySize || undefined} />
          </Field>
          <Field label={t('settings.maxParty')}>
            <NumberInput {...number('maxPartySize')} min={form.minPartySize || 1} max={200} />
          </Field>
          <Field label={t('settings.horizon')} hint={t('settings.horizonHint')}>
            <NumberInput {...number('bookingHorizonDays')} min={1} max={365} />
          </Field>
        </div>
        <ErrorNotice error={save.error} />
        {save.isSuccess && (
          <p role="status" className="ok">
            {t('app.saved')}
          </p>
        )}
        <Button type="submit" variant="primary" disabled={save.isPending}>
          {t('app.save')}
        </Button>
      </form>
    </Panel>
  )
}

/** Cannot be taken back, so it takes typing the name. */
function CloseForGood() {
  const { t } = useTranslation()
  const { restaurant, id, slug } = useHere()
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const [asking, setAsking] = useState(false)
  const [typed, setTyped] = useState('')
  const close = useAction(
    () => restaurants.update(id, { name: restaurant.name, status: 'RETIRED', expectedVersion: restaurant.version }),
    {
      stale: [],
      onDone: (closed) => {
        void navigate('/moji-restorani')
        queryClient.setQueryData(['restaurant', slug], closed)
        void queryClient.invalidateQueries({ queryKey: ['my-restaurants'] })
      },
    },
  )
  return (
    <Panel title={t('settings.closeForGood')}>
      <p>{t('settings.closeForGoodHint')}</p>
      <Button variant="danger" onClick={() => setAsking(true)}>
        {t('settings.closeForGood')}
      </Button>
      {asking && (
        <Confirm
          title={t('settings.closeForGoodTitle', { name: restaurant.name })}
          confirm={t('settings.closeForGood')}
          busy={close.isPending || typed.trim() !== restaurant.name}
          error={close.error}
          onConfirm={() => close.mutate()}
          onClose={() => setAsking(false)}
        >
          <p className="flush">{t('settings.closeForGoodBody')}</p>
          <Field label={t('settings.typeName', { name: restaurant.name })}>
            <input className="input" value={typed} onChange={(e) => setTyped(e.target.value)} />
          </Field>
        </Confirm>
      )}
    </Panel>
  )
}

function Photos() {
  const { t } = useTranslation()
  const { id } = useHere()
  const photos = useQuery({ queryKey: ['photos', id], queryFn: () => restaurants.photos(id) })
  const [caption, setCaption] = useState('')
  const add = useAction(async (file: File) => restaurants.addPhoto(id, caption.trim(), await shrink(file)), {
    stale: ['photos'],
    onDone: () => setCaption(''),
  })
  const remove = useAction((photoId: string) => restaurants.removePhoto(id, photoId), { stale: ['photos'] })
  return (
    <Panel title={t('settings.photos')}>
      <Loaded query={photos}>
        {({ photos: all }) => (
          <div className="stack">
            {all.length === 0 && <p className="dim flush">{t('settings.noPhotos')}</p>}
            <div className="gallery">
              {all.map((photo) => (
                <figure key={photo.id?.value} className="stack stack--tight flush">
                  <Photo restaurantId={id} photoId={photo.id!.value} caption={photo.caption} />
                  <figcaption className="row row--between">
                    <span className="small dim">{photo.caption}</span>
                    <Button small variant="danger" disabled={remove.isPending} onClick={() => remove.mutate(photo.id!.value)}>
                      {t('app.remove')}
                    </Button>
                  </figcaption>
                </figure>
              ))}
            </div>
            {all.length < MOST_PHOTOS && (
              <div className="pair">
                <Field label={t('settings.caption')}>
                  <input className="input" maxLength={120} value={caption} onChange={(e) => setCaption(e.target.value)} />
                </Field>
                <div className="field">
                  {/* The browser's own control speaks the browser's language, not the page's. */}
                  <label className="button file">
                    {t(add.isPending ? 'app.sending' : 'settings.addPhoto')}
                    <input
                      className="sr-only"
                      type="file"
                      accept="image/jpeg,image/png,image/webp"
                      disabled={add.isPending}
                      onChange={(event) => {
                        const file = event.target.files?.[0]
                        event.target.value = ''
                        if (file) add.mutate(file)
                      }}
                    />
                  </label>
                  <span className="field__hint">{t('settings.photoHint')}</span>
                </div>
              </div>
            )}
            <ErrorNotice error={add.error ?? remove.error} />
          </div>
        )}
      </Loaded>
    </Panel>
  )
}

function ServiceCharge() {
  const { t } = useTranslation()
  const { id } = useHere()
  const settings = useQuery({ queryKey: ['billing-settings', id], queryFn: () => pos.settings(id) })
  return (
    <Panel title={t('till.service')}>
      <Loaded query={settings}>{({ serviceChargePercent }) => <ChargeForm percent={serviceChargePercent} />}</Loaded>
    </Panel>
  )
}

function ChargeForm({ percent }: { percent: string }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const [text, setText] = useDraft(formatQuantity(percent))
  const parsed = parseDecimal(text)
  const save = useAction(() => pos.saveSettings(id, parsed ?? '0'), { stale: ['billing-settings'] })
  return (
    <form
      onSubmit={(event) => {
        event.preventDefault()
        save.mutate()
      }}
    >
      <Field label={t('settings.servicePercent')} hint={t('settings.serviceHint')}>
        <input className="input input--short" inputMode="decimal" required value={text} onChange={(e) => setText(e.target.value)} />
      </Field>
      <ErrorNotice error={save.error} />
      {save.isSuccess && (
        <p role="status" className="ok">
          {t('app.saved')}
        </p>
      )}
      <Button type="submit" variant="primary" disabled={save.isPending || parsed === null}>
        {t('app.save')}
      </Button>
    </form>
  )
}
