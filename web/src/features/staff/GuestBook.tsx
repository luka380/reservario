import { useDeferredValue, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { keepPreviousData, useQuery } from '@tanstack/react-query'
import { booking } from '@/api/booking'
import { uuid } from '@/api/request'
import { Badge, Button, Empty, ErrorNotice, Field, Loaded, Page, Panel, Sheet } from '@/components/ui'
import { useAction, useHere } from '@/routes/here'
import type { Guest } from '@/api/gen/reservario/reservation/v1/reservation_service_pb.js'

/** The people who come here, and what the staff would like to remember about them. */
export default function GuestBook() {
  const { t } = useTranslation()
  const { id, can } = useHere()
  const [text, setText] = useState('')
  const query = useDeferredValue(text.trim())
  const [editing, setEditing] = useState<Guest | 'new' | null>(null)
  const guests = useQuery({
    queryKey: ['guests', id, query],
    placeholderData: keepPreviousData,
    queryFn: () => booking.guests(id, query),
  })
  const refused = !can('reservation:modify') && t('errors.PERMISSION_DENIED')

  return (
    <Page
      title={t('pages.guests')}
      subtitle={t('guests.subtitle')}
      actions={
        <Button variant="primary" disabledReason={refused} onClick={() => setEditing('new')}>
          {t('guests.add')}
        </Button>
      }
    >
      <Field label={t('app.search')}>
        <input className="input" type="search" placeholder={t('guests.searchHint')} value={text} onChange={(e) => setText(e.target.value)} />
      </Field>
      <Loaded query={guests}>
        {({ guests: found }) =>
          found.length === 0 ? (
            <Empty title={t(query ? 'guests.noMatch' : 'guests.none')} hint={query ? undefined : t('guests.noneHint')} />
          ) : (
            <Panel>
              <ul className="list">
                {found.map((guest) => (
                  <li key={guest.id?.value} className="row row--between">
                    <div className="grow">
                      <div className="row">
                        <strong>{guest.fullName}</strong>
                        {guest.tags.map((tag) => (
                          <Badge key={tag}>{tag}</Badge>
                        ))}
                        {guest.noShowCount > 0 && <Badge tone="warn">{t('guests.noShows', { count: guest.noShowCount })}</Badge>}
                      </div>
                      <div className="small dim break">
                        {[guest.phone, guest.email, t('guests.visits', { count: guest.visitsCount })].filter(Boolean).join(' · ')}
                      </div>
                      {guest.note && <div className="small">{guest.note}</div>}
                    </div>
                    <Button small disabledReason={refused} onClick={() => setEditing(guest)}>
                      {t('app.edit')}
                    </Button>
                  </li>
                ))}
              </ul>
            </Panel>
          )
        }
      </Loaded>
      {editing && <GuestSheet guest={editing === 'new' ? null : editing} onClose={() => setEditing(null)} />}
    </Page>
  )
}

function GuestSheet({ guest, onClose }: { guest: Guest | null; onClose: () => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const [form, setForm] = useState({
    fullName: guest?.fullName ?? '',
    phone: guest?.phone ?? '',
    email: guest?.email ?? '',
    tags: guest?.tags.join(', ') ?? '',
    note: guest?.note ?? '',
  })
  const field = (name: keyof typeof form) => ({
    className: 'input',
    value: form[name],
    onChange: (event: React.ChangeEvent<HTMLInputElement | HTMLTextAreaElement>) => setForm({ ...form, [name]: event.target.value }),
  })
  const save = useAction(
    () =>
      booking.saveGuest(id, {
        ...form,
        id: guest?.id && uuid(guest.id.value),
        userId: guest?.userId && uuid(guest.userId.value),
        tags: form.tags.split(',').map((tag) => tag.trim()).filter(Boolean),
      }),
    { stale: ['guests', 'reservations'], onDone: onClose },
  )
  return (
    <Sheet title={t(guest ? 'guests.edit' : 'guests.add')} onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          save.mutate()
        }}
      >
        <Field label={t('booking.name')}>
          <input {...field('fullName')} required maxLength={120} />
        </Field>
        <div className="pair">
          <Field label={t('booking.phone')}>
            <input {...field('phone')} type="tel" maxLength={30} />
          </Field>
          <Field label={t('booking.email')}>
            <input {...field('email')} type="email" maxLength={254} />
          </Field>
        </div>
        <Field label={t('guests.tags')} hint={t('guests.tagsHint')}>
          <input {...field('tags')} />
        </Field>
        <Field label={t('guests.note')} hint={t('guests.noteHint')}>
          <textarea {...field('note')} maxLength={500} />
        </Field>
        <ErrorNotice error={save.error} />
        <div className="row row--end">
          <Button onClick={onClose}>{t('app.cancel')}</Button>
          <Button type="submit" variant="primary" disabled={save.isPending}>
            {t('app.save')}
          </Button>
        </div>
      </form>
    </Sheet>
  )
}
