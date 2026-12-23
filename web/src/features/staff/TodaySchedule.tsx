import { useState } from 'react'
import { useParams } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { restaurants, schedules } from '@/api/endpoints'
import { formatTime, instantOf, isoToday } from '@/lib/format'
import { Button, ErrorNotice, Field, Panel, Spinner, inputStyle } from '@/components/ui'

/**
 * Today, and only today.
 *
 * The kitchen runs out of gas at eight and the host needs to close the rest of the evening
 * without a manager. That edit is marked as a human one, and re-materialising the schedule
 * will step around it rather than overwrite it — which is the whole reason it is a separate
 * permission and a separate screen from the schedule editor.
 */
export default function TodaySchedule() {
  const { slug = '' } = useParams()
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const [note, setNote] = useState('')

  const restaurant = useQuery({ queryKey: ['restaurant', slug], queryFn: () => restaurants.get(slug) })
  const restaurantId = restaurant.data?.id?.value
  const timezone = restaurant.data?.timezone ?? 'Europe/Belgrade'

  const today = useQuery({
    queryKey: ['days', restaurantId, isoToday()],
    enabled: Boolean(restaurantId),
    queryFn: () => schedules.day(restaurantId!, isoToday()),
  })

  const edit = useMutation({
    mutationFn: (status: string) => schedules.editToday(restaurantId!, { status, note }),
    onSuccess: () => void queryClient.invalidateQueries({ queryKey: ['days', restaurantId] }),
  })

  if (restaurant.isPending || today.isPending) return <Spinner />
  if (restaurant.error) return <ErrorNotice error={restaurant.error} />
  if (today.error) return <ErrorNotice error={today.error} />
  const day = today.data

  return (
    <div style={{ maxWidth: 620, margin: '0 auto', padding: 'var(--sp-5)' }}>
      <Panel title={t('schedule.today')} actions={<span style={{ color: 'var(--c-text-dim)' }}>{t(`schedule.source.${day.source}`, { defaultValue: day.source })}</span>}>
        {day.windows.map((window) => (
          <p key={`${window.name}-${window.opensAt?.seconds}`} style={{ margin: 'var(--sp-1) 0' }}>
            <strong>{window.name}</strong> · {formatTime(instantOf(window.opensAt), timezone)}–
            {formatTime(instantOf(window.closesAt), timezone)}
          </p>
        ))}
        {day.status === 'CLOSED' && <p>{t('schedule.closedDay')}</p>}

        <Field label={t('booking.note')}>
          <input value={note} onChange={(e) => setNote(e.target.value)} style={inputStyle} />
        </Field>

        {edit.error != null && <ErrorNotice error={edit.error} />}

        <div style={{ display: 'flex', gap: 'var(--sp-2)' }}>
          <Button variant="danger" disabled={edit.isPending} onClick={() => edit.mutate('CLOSED')}>
            {t('schedule.closedDay')}
          </Button>
          <Button disabled={edit.isPending} onClick={() => edit.mutate('OPEN')}>
            {t('app.save')}
          </Button>
        </div>
      </Panel>
    </div>
  )
}
