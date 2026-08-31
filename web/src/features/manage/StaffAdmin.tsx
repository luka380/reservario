import { useState } from 'react'
import { useParams } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { restaurants, staff as staffApi } from '@/api/endpoints'
import { useCan } from '@/auth/permissions'
import { formatTime, instantOf, isoToday } from '@/lib/format'
import { Button, ErrorNotice, Field, Panel, Spinner, inputStyle } from '@/components/ui'

const POSITIONS = ['SERVER', 'HOST', 'BARTENDER', 'MANAGER', 'CHEF'] as const

export default function StaffAdmin() {
  const { slug = '' } = useParams()
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const [date, setDate] = useState(isoToday())
  const [form, setForm] = useState({ displayName: '', position: 'SERVER' })

  const restaurant = useQuery({ queryKey: ['restaurant', slug], queryFn: () => restaurants.get(slug) })
  const restaurantId = restaurant.data?.id?.value
  const timezone = restaurant.data?.timezone ?? 'Europe/Belgrade'
  const canManage = useCan('staff:manage', restaurantId)
  const canShift = useCan('shift:manage', restaurantId)

  const list = useQuery({
    queryKey: ['staff', restaurantId],
    enabled: Boolean(restaurantId),
    queryFn: () => staffApi.list(restaurantId!),
  })

  const roster = useQuery({
    queryKey: ['roster', restaurantId, date],
    enabled: Boolean(restaurantId),
    queryFn: () => staffApi.roster(restaurantId!, date),
  })

  const add = useMutation({
    mutationFn: () => staffApi.upsert(restaurantId!, form),
    onSuccess: () => {
      setForm({ displayName: '', position: 'SERVER' })
      void queryClient.invalidateQueries({ queryKey: ['staff', restaurantId] })
    },
  })

  const publish = useMutation({
    mutationFn: () => staffApi.publishShifts(restaurantId!, date),
    onSuccess: () => void queryClient.invalidateQueries({ queryKey: ['roster', restaurantId] }),
  })

  if (restaurant.isPending) return <Spinner />
  if (restaurant.error) return <ErrorNotice error={restaurant.error} />

  return (
    <div style={{ display: 'grid', gridTemplateColumns: 'minmax(0, 1fr) minmax(0, 1fr)', gap: 'var(--sp-4)', padding: 'var(--sp-4)', alignItems: 'start' }}>
      <Panel title={t('staff.title')}>
        {list.isPending && <Spinner />}
        {list.error != null && <ErrorNotice error={list.error} />}
        {list.data?.staff.map((member) => (
          <div key={member.id?.value} style={{ display: 'flex', justifyContent: 'space-between', padding: 'var(--sp-2) 0', borderTop: '1px solid var(--c-border)' }}>
            <span>{member.displayName}</span>
            <span style={{ color: 'var(--c-text-dim)' }}>
              {t(`staff.position.${member.position}`, { defaultValue: member.position })}
            </span>
          </div>
        ))}

        {add.error != null && <ErrorNotice error={add.error} />}

        <div style={{ marginTop: 'var(--sp-4)', borderTop: '1px solid var(--c-border)', paddingTop: 'var(--sp-3)' }}>
          <Field label={t('auth.displayName')}>
            <input value={form.displayName} onChange={(e) => setForm({ ...form, displayName: e.target.value })} style={inputStyle} />
          </Field>
          <Field label={t('staff.position.SERVER')}>
            <select value={form.position} onChange={(e) => setForm({ ...form, position: e.target.value })} style={inputStyle}>
              {POSITIONS.map((position) => (
                <option key={position} value={position}>
                  {t(`staff.position.${position}`)}
                </option>
              ))}
            </select>
          </Field>
          <Button
            variant="primary"
            disabled={add.isPending || form.displayName.trim().length === 0}
            disabledReason={canManage ? undefined : t('errors.PERMISSION_DENIED')}
            onClick={() => add.mutate()}
          >
            {t('staff.addStaff')}
          </Button>
        </div>
      </Panel>

      <Panel
        title={t('staff.roster')}
        actions={
          <span style={{ display: 'flex', gap: 'var(--sp-2)' }}>
            <input type="date" value={date} onChange={(e) => setDate(e.target.value)} style={{ ...inputStyle, width: 160 }} />
            <Button
              disabled={publish.isPending}
              disabledReason={canShift ? undefined : t('errors.PERMISSION_DENIED')}
              onClick={() => publish.mutate()}
            >
              {t('staff.publish')}
            </Button>
          </span>
        }
      >
        {roster.isPending && <Spinner />}
        {roster.error != null && <ErrorNotice error={roster.error} />}
        {publish.error != null && <ErrorNotice error={publish.error} />}

        {roster.data?.shifts.map((shift) => (
          <div key={shift.id?.value} style={{ display: 'flex', justifyContent: 'space-between', padding: 'var(--sp-2) 0', borderTop: '1px solid var(--c-border)' }}>
            <span>{shift.staffDisplayName}</span>
            <span style={{ color: 'var(--c-text-dim)' }}>
              {formatTime(instantOf(shift.startsAt), timezone)}–{formatTime(instantOf(shift.endsAt), timezone)} ·{' '}
              {shift.status}
            </span>
          </div>
        ))}
        {roster.data?.shifts.length === 0 && <p style={{ color: 'var(--c-text-dim)' }}>{t('app.none')}</p>}

        {roster.data && roster.data.assignments.length > 0 && (
          <>
            <h3 style={{ fontSize: 'var(--fs-base)', marginBottom: 'var(--sp-2)' }}>{t('staff.assignments')}</h3>
            {roster.data.assignments.map((assignment) => (
              <div key={assignment.id?.value} style={{ color: 'var(--c-text-dim)', fontSize: 'var(--fs-sm)' }}>
                {assignment.scopeType} · {formatTime(instantOf(assignment.from), timezone)}–
                {formatTime(instantOf(assignment.to), timezone)}
              </div>
            ))}
          </>
        )}
      </Panel>
    </div>
  )
}
