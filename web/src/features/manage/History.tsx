import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useInfiniteQuery, useQuery } from '@tanstack/react-query'
import { timeline } from '@/api/history'
import { schedules } from '@/api/schedules'
import { staff } from '@/api/staff'
import { Entries } from '@/components/TimelineOf'
import { Button, Empty, ErrorNotice, Field, Page, Panel, Spinner } from '@/components/ui'
import { addDays, startOfBusiness, type IsoDate } from '@/lib/dates'
import { hoursOf, useHere } from '@/routes/here'

const STREAMS = ['RESERVATION', 'TABLE', 'SCHEDULE', 'ORDER', 'SESSION', 'SHIFT', 'RESTAURANT', 'USER']
const NOTHING = { text: '', streamType: '', actorUserId: '', from: '', to: '' }

/** Everything that has been done at the restaurant, and by whom. Nothing can be removed from it. */
export default function History() {
  const { t } = useTranslation()
  const { id, timezone } = useHere()
  const [form, setForm] = useState(NOTHING)
  const [filter, setFilter] = useState(NOTHING)
  const people = useQuery({ queryKey: ['staff', id, true], queryFn: () => staff.list(id, true) })
  // An evening goes on past midnight here too, as it does for its takings.
  const beginning = async (date: IsoDate) => {
    const { days } = await schedules.days(id, addDays(date, -1), date)
    return new Date(startOfBusiness(date, hoursOf(days), timezone)).toISOString()
  }
  const pages = useInfiniteQuery({
    queryKey: ['timeline', id, 'search', filter],
    initialPageParam: '',
    queryFn: async ({ pageParam }) =>
      timeline.search(id, {
        text: filter.text || undefined,
        streamType: filter.streamType || undefined,
        actorUserId: filter.actorUserId || undefined,
        from: filter.from ? await beginning(filter.from) : undefined,
        to: filter.to ? await beginning(addDays(filter.to, 1)) : undefined,
        cursor: pageParam || undefined,
      }),
    getNextPageParam: (last) => last.page?.nextCursor || undefined,
  })
  const entries = pages.data?.pages.flatMap((page) => page.entries) ?? []

  return (
    <Page title={t('pages.history')} subtitle={t('history.subtitle')}>
      <Panel>
        <form
          onSubmit={(event) => {
            event.preventDefault()
            setFilter(form)
          }}
        >
          <div className="pair">
            <Field label={t('app.search')}>
              <input className="input" type="search" maxLength={100} value={form.text} onChange={(e) => setForm({ ...form, text: e.target.value })} />
            </Field>
            <Field label={t('history.what')}>
              <select className="input" value={form.streamType} onChange={(e) => setForm({ ...form, streamType: e.target.value })}>
                <option value="">{t('app.all')}</option>
                {STREAMS.map((stream) => (
                  <option key={stream} value={stream}>
                    {t(`history.stream.${stream}`)}
                  </option>
                ))}
              </select>
            </Field>
            <Field label={t('history.who')}>
              <select className="input" value={form.actorUserId} onChange={(e) => setForm({ ...form, actorUserId: e.target.value })}>
                <option value="">{t('app.all')}</option>
                {people.data?.staff.map((member) => (
                  <option key={member.id?.value} value={member.userId?.value}>
                    {member.displayName}
                  </option>
                ))}
              </select>
            </Field>
            <Field label={t('app.fromDate')}>
              <input className="input" type="date" value={form.from} onChange={(e) => setForm({ ...form, from: e.target.value })} />
            </Field>
            <Field label={t('app.toDate')}>
              <input className="input" type="date" min={form.from} value={form.to} onChange={(e) => setForm({ ...form, to: e.target.value })} />
            </Field>
          </div>
          <div className="row">
            <Button type="submit" variant="primary">
              {t('app.search')}
            </Button>
            <Button
              onClick={() => {
                setForm(NOTHING)
                setFilter(NOTHING)
              }}
            >
              {t('history.clear')}
            </Button>
          </div>
        </form>
      </Panel>
      <ErrorNotice error={pages.error} onRetry={() => void pages.refetch()} />
      {pages.isPending && <Spinner />}
      {pages.data && entries.length === 0 && <Empty title={t('history.empty')} />}
      {entries.length > 0 && (
        <Panel>
          <Entries entries={entries} timezone={timezone} />
        </Panel>
      )}
      {pages.hasNextPage && (
        <Button full disabled={pages.isFetchingNextPage} onClick={() => void pages.fetchNextPage()}>
          {t('history.older')}
        </Button>
      )}
    </Page>
  )
}
