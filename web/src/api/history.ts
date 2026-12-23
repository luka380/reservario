import { get, send } from './request'
import { TimelinePageSchema } from '@/api/gen/reservario/timeline/v1/timeline_service_pb.js'
import { ListNotificationsResponseSchema, UnreadCountSchema } from '@/api/gen/reservario/notification/v1/notification_service_pb.js'

export type StreamType = 'RESERVATION' | 'TABLE' | 'SCHEDULE' | 'ORDER' | 'SESSION' | 'SHIFT' | 'RESTAURANT' | 'USER'

export interface TimelineFilter {
  text?: string
  streamType?: string
  actorUserId?: string
  from?: string
  to?: string
  cursor?: string
}

export const timeline = {
  latest: (id: string, size: number) => get(TimelinePageSchema, `/restaurants/${id}/timeline`, { size }),
  search: (id: string, filter: TimelineFilter) => get(TimelinePageSchema, `/restaurants/${id}/timeline/search`, { ...filter }),
  of: (id: string, streamType: StreamType, streamId: string) =>
    get(TimelinePageSchema, `/restaurants/${id}/timeline/${streamType}/${streamId}`),
}

export const notifications = {
  list: () => get(ListNotificationsResponseSchema, '/notifications'),
  unreadCount: () => get(UnreadCountSchema, '/notifications/unread-count'),
  markRead: (id: string) => send('post', `/notifications/${id}/read`),
  markAllRead: () => send('post', '/notifications/read-all'),
}
