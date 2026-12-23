import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { schedules } from '@/api/schedules'
import { Button, ErrorNotice, Field, Loaded, NumberInput, Panel } from '@/components/ui'
import { people } from '@/lib/format'
import { useAction, useHere } from '@/routes/here'

interface Band {
  minParty: number
  maxParty: number
  minutes: number
}

/** How long a table is kept for a party. Larger ones stay longer. */
export function TurnTimes() {
  const { t } = useTranslation()
  const { id } = useHere()
  const turnTimes = useQuery({ queryKey: ['turn-times', id], queryFn: () => schedules.turnTimes(id) })
  const save = useAction((bands: Band[]) => schedules.saveTurnTimes(id, bands), { stale: ['turn-times', 'day-grid'] })
  return (
    <Panel title={t('hours.turnTimes')}>
      <p className="dim">{t('hours.turnTimesHint')}</p>
      <Loaded query={turnTimes}>
        {({ bands }) => <Bands key={JSON.stringify(bands.map((b) => [b.minParty, b.maxParty, b.minutes]))} stored={bands} busy={save.isPending} onSave={save.mutate} />}
      </Loaded>
      <ErrorNotice error={save.error} />
      {save.isSuccess && (
        <p role="status" className="ok flush">
          {t('app.saved')}
        </p>
      )}
    </Panel>
  )
}

function Bands({ stored, busy, onSave }: { stored: Band[]; busy: boolean; onSave: (bands: Band[]) => void }) {
  const { t } = useTranslation()
  const [bands, setBands] = useState<Band[]>(() => stored.map(({ minParty, maxParty, minutes }) => ({ minParty, maxParty, minutes })))
  const change = (index: number, part: Partial<Band>) => setBands(bands.map((band, i) => (i === index ? { ...band, ...part } : band)))
  const last = bands.at(-1)

  return (
    <form
      className="stack"
      onSubmit={(event) => {
        event.preventDefault()
        onSave(bands)
      }}
    >
      {bands.length === 0 && <p className="dim flush">{t('hours.defaultTurn')}</p>}
      {bands.map((band, index) => (
        <div key={index} className="row row--top" role="group" aria-label={`${band.minParty}–${people(band.maxParty)}`}>
          <Field label={t('hours.minParty')}>
            <NumberInput className="input input--short" min={1} required value={band.minParty} onChange={(value) => change(index, { minParty: value })} />
          </Field>
          <Field label={t('hours.maxParty')}>
            <NumberInput className="input input--short" min={band.minParty} required value={band.maxParty} onChange={(value) => change(index, { maxParty: value })} />
          </Field>
          <Field label={t('hours.minutes')}>
            <NumberInput className="input input--short" min={15} max={480} step={15} required value={band.minutes} onChange={(value) => change(index, { minutes: value })} />
          </Field>
          <Button small variant="danger" onClick={() => setBands(bands.filter((_, i) => i !== index))}>
            {t('app.remove')}
          </Button>
        </div>
      ))}
      <div className="row">
        <Button onClick={() => setBands([...bands, { minParty: (last?.maxParty ?? 0) + 1, maxParty: (last?.maxParty ?? 0) + 2, minutes: (last?.minutes ?? 75) + 15 }])}>
          {t('hours.addBand')}
        </Button>
        <Button type="submit" variant="primary" disabled={busy}>
          {t('app.save')}
        </Button>
      </div>
    </form>
  )
}
