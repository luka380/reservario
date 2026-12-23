import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { notifications } from '@/api/endpoints'
import { formatDateTime, instantOf } from '@/lib/format'
import { Button, ErrorNotice, Spinner } from './ui'

/**
 * What has happened to your bookings since you last looked.
 *
 * Polled once a minute rather than streamed: the live stream belongs to a restaurant and
 * needs a staff role, and the people with notifications are guests, who have neither.
 */
export function NotificationBell() {
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const [open, setOpen] = useState(false)

  const unread = useQuery({
    queryKey: ['notifications', 'unread'],
    queryFn: () => notifications.unreadCount(),
    refetchInterval: 60_000,
  })
  const list = useQuery({
    queryKey: ['notifications', 'list'],
    enabled: open,
    // Opening the panel is asking what is new, so a cached answer is the wrong one.
    staleTime: 0,
    queryFn: () => notifications.list(),
  })
  const markAllRead = useMutation({
    mutationFn: () => notifications.markAllRead(),
    onSuccess: () => void queryClient.invalidateQueries({ queryKey: ['notifications'] }),
  })

  const count = unread.data?.count ?? 0
  const label = count > 0 ? t('notifications.unread', { count }) : t('nav.notifications')
  // The moment a message was sent is read on the reader's own clock. Unlike a booking, it
  // does not happen at a restaurant.
  const timezone = Intl.DateTimeFormat().resolvedOptions().timeZone

  return (
    <div
      style={{ position: 'relative' }}
      onKeyDown={(e) => {
        if (e.key === 'Escape') setOpen(false)
      }}
      onBlur={(e) => {
        if (e.relatedTarget && !e.currentTarget.contains(e.relatedTarget)) setOpen(false)
      }}
    >
      <button
        type="button"
        aria-label={label}
        title={label}
        aria-expanded={open}
        onClick={() => setOpen(!open)}
        style={{
          position: 'relative',
          display: 'inline-flex',
          alignItems: 'center',
          justifyContent: 'center',
          minWidth: 'var(--tap)',
          minHeight: 'var(--tap)',
          border: '1px solid var(--c-border)',
          borderRadius: 'var(--radius-pill)',
          background: 'transparent',
          color: 'var(--c-text)',
          cursor: 'pointer',
        }}
      >
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" aria-hidden>
          <path d="M6 9a6 6 0 0 1 12 0c0 6 2.5 7.5 2.5 7.5h-17S6 15 6 9" strokeLinejoin="round" />
          <path d="M10 20a2 2 0 0 0 4 0" strokeLinecap="round" />
        </svg>
        {count > 0 && (
          <span
            aria-hidden
            style={{
              position: 'absolute',
              top: -4,
              right: -4,
              minWidth: 20,
              padding: '0 5px',
              borderRadius: 'var(--radius-pill)',
              background: 'var(--c-accent)',
              color: 'var(--c-accent-text)',
              fontSize: 12,
              fontWeight: 600,
              lineHeight: '20px',
              textAlign: 'center',
            }}
          >
            {count > 99 ? '99+' : count}
          </span>
        )}
      </button>

      {open && (
        <section
          aria-label={t('nav.notifications')}
          style={{
            position: 'absolute',
            right: 0,
            top: 'calc(100% + var(--sp-2))',
            width: 'min(360px, 90vw)',
            maxHeight: '70vh',
            overflow: 'auto',
            padding: 'var(--sp-4)',
            background: 'var(--c-surface)',
            border: '1px solid var(--c-border)',
            borderRadius: 'var(--radius-lg)',
            boxShadow: 'var(--shadow)',
          }}
        >
          {list.isPending && <Spinner />}
          {(list.error ?? markAllRead.error) != null && <ErrorNotice error={list.error ?? markAllRead.error} />}
          {list.data?.notifications.length === 0 && (
            <p style={{ margin: 0, color: 'var(--c-text-dim)' }}>{t('notifications.empty')}</p>
          )}
          {count > 0 && (
            <Button
              disabled={markAllRead.isPending}
              onClick={() => markAllRead.mutate()}
              style={{ width: '100%', marginBottom: 'var(--sp-3)' }}
            >
              {t('notifications.markAllRead')}
            </Button>
          )}
          <ul style={{ listStyle: 'none', margin: 0, padding: 0, display: 'grid', gap: 'var(--sp-3)' }}>
            {list.data?.notifications.map((notification) => (
              <li key={notification.id?.value}>
                <div style={{ fontWeight: notification.read ? 400 : 700 }}>{notification.title}</div>
                <div style={{ fontSize: 'var(--fs-sm)' }}>{notification.body}</div>
                <div style={{ fontSize: 'var(--fs-sm)', color: 'var(--c-text-dim)' }}>
                  {formatDateTime(instantOf(notification.createdAt), timezone)}
                </div>
              </li>
            ))}
          </ul>
        </section>
      )}
    </div>
  )
}
