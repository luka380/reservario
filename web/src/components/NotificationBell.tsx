import { useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { notifications } from '@/api/history'
import { instantOf } from '@/lib/dates'
import { formatDateTime } from '@/lib/format'
import type { Notification } from '@/api/gen/reservario/notification/v1/notification_service_pb.js'
import { Button, ErrorNotice, Loaded } from './ui'

/** Polled, because the live feed belongs to a restaurant and guests have no part in it. */
export function NotificationBell() {
  const { t } = useTranslation()
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const [open, setOpen] = useState(false)

  const unread = useQuery({
    queryKey: ['notifications', 'unread'],
    queryFn: notifications.unreadCount,
    refetchInterval: 60_000,
  })
  const list = useQuery({
    queryKey: ['notifications', 'list'],
    enabled: open,
    staleTime: 0,
    queryFn: notifications.list,
  })
  const reread = () => queryClient.invalidateQueries({ queryKey: ['notifications'] })
  const markRead = useMutation({ mutationFn: notifications.markRead, onSettled: reread })
  const markAllRead = useMutation({ mutationFn: notifications.markAllRead, onSuccess: reread })

  const follow = (notification: Notification) => {
    if (!notification.read) markRead.mutate(notification.id!.value)
    if (!notification.link) return
    setOpen(false)
    void navigate(notification.link)
  }

  const count = unread.data?.count ?? 0
  const label = count > 0 ? t('notifications.unread', { count }) : t('notifications.title')
  // When a message was sent is read on the reader's own clock; it did not happen at a restaurant.
  const timezone = Intl.DateTimeFormat().resolvedOptions().timeZone

  return (
    <div
      className="bell"
      onKeyDown={(event) => {
        if (event.key === 'Escape') setOpen(false)
      }}
      onBlur={(event) => {
        if (event.relatedTarget && !event.currentTarget.contains(event.relatedTarget)) setOpen(false)
      }}
    >
      <Button className="button--round" aria-label={label} title={label} aria-expanded={open} onClick={() => setOpen(!open)}>
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" aria-hidden>
          <path d="M6 9a6 6 0 0 1 12 0c0 6 2.5 7.5 2.5 7.5h-17S6 15 6 9" strokeLinejoin="round" />
          <path d="M10 20a2 2 0 0 0 4 0" strokeLinecap="round" />
        </svg>
        {count > 0 && (
          <span aria-hidden className="bell__count">
            {count > 99 ? '99+' : count}
          </span>
        )}
      </Button>

      {open && (
        <section aria-label={t('notifications.title')} className="popover stack">
          <ErrorNotice error={markAllRead.error} />
          {count > 0 && (
            <Button full disabled={markAllRead.isPending} onClick={() => markAllRead.mutate()}>
              {t('notifications.markAllRead')}
            </Button>
          )}
          <Loaded query={list}>
            {({ notifications: messages }) =>
              messages.length === 0 ? (
                <p className="dim flush">{t('notifications.empty')}</p>
              ) : (
                <ul className="list">
                  {messages.map((message) => (
                    <li key={message.id?.value}>
                      <div className={message.read ? undefined : 'strong'}>{message.title}</div>
                      <div className="small">{message.body}</div>
                      <div className="row row--between">
                        <span className="small dim">{formatDateTime(instantOf(message.createdAt), timezone)}</span>
                        {(message.link || !message.read) && (
                          <Button small variant="quiet" onClick={() => follow(message)}>
                            {t(message.link ? 'notifications.open' : 'notifications.markRead')}
                          </Button>
                        )}
                      </div>
                    </li>
                  ))}
                </ul>
              )
            }
          </Loaded>
        </section>
      )}
    </div>
  )
}
