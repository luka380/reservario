import { useTranslation } from 'react-i18next'
import type { MessageInitShape } from '@bufbuild/protobuf'
import { uuids } from '@/api/request'
import { clockIn, instantOf, msOf } from '@/lib/dates'
import type { Area } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'
import type { BusinessDayWindow, ServiceWindow, ServiceWindowSchema } from '@/api/gen/reservario/restaurant/v1/schedule_service_pb.js'
import { Button, Check, Field, NumberInput } from './ui'

/** One service, such as lunch, by the clock on the restaurant's wall. */
export interface WindowForm {
  name: string
  opensAt: string
  closesAt: string
  slotMode: string
  interval: number
  lastSeating: number
  covers: number
  areaIds: string[]
}

export const newWindow = (name: string): WindowForm => ({
  name,
  opensAt: '12:00',
  closesAt: '23:00',
  slotMode: 'FIXED',
  interval: 30,
  lastSeating: 60,
  covers: 0,
  areaIds: [],
})

export const fromRule = (window: ServiceWindow): WindowForm => ({
  name: window.name,
  opensAt: window.opensAt.slice(0, 5),
  closesAt: window.closesAt.slice(0, 5),
  slotMode: window.slotMode,
  interval: window.slotIntervalMinutes,
  lastSeating: window.lastSeatingMinutesBeforeClose,
  covers: window.maxCoversPerInterval,
  areaIds: window.areaIds.map((area) => area.value),
})

export const fromDay = (window: BusinessDayWindow, timezone: string): WindowForm => ({
  name: window.name,
  opensAt: clockIn(instantOf(window.opensAt)!, timezone),
  closesAt: clockIn(instantOf(window.closesAt)!, timezone),
  slotMode: window.slotMode,
  interval: window.slotIntervalMinutes,
  lastSeating: Math.round((msOf(window.closesAt) - msOf(window.lastSeatingAt)) / 60_000),
  covers: window.maxCoversPerInterval,
  areaIds: window.areaIds.map((area) => area.value),
})

/** A service that closes at or before the hour it opens goes on past midnight. */
const crossesMidnight = (window: WindowForm) => window.closesAt <= window.opensAt

export const toRequest = (windows: WindowForm[]): MessageInitShape<typeof ServiceWindowSchema>[] =>
  windows.map((window, displayOrder) => ({
    name: window.name.trim(),
    opensAt: window.opensAt,
    closesAt: window.closesAt,
    crossesMidnight: crossesMidnight(window),
    slotMode: window.slotMode,
    slotIntervalMinutes: window.interval,
    lastSeatingMinutesBeforeClose: window.lastSeating,
    maxCoversPerInterval: window.covers,
    displayOrder,
    areaIds: uuids(window.areaIds),
  }))

export function WindowsEditor({ windows, areas, onChange }: { windows: WindowForm[]; areas: Area[]; onChange: (windows: WindowForm[]) => void }) {
  const { t } = useTranslation()
  const change = (index: number, part: Partial<WindowForm>) => onChange(windows.map((window, i) => (i === index ? { ...window, ...part } : window)))

  return (
    <div className="stack">
      {windows.map((window, index) => (
        <fieldset key={index} className="notice">
          <legend className="sr-only">{window.name || t('hours.service')}</legend>
          <div className="row row--top">
            <div className="grow">
              <Field label={t('hours.serviceName')}>
                <input className="input" required maxLength={60} value={window.name} onChange={(e) => change(index, { name: e.target.value })} />
              </Field>
            </div>
            <Button small variant="danger" onClick={() => onChange(windows.filter((_, i) => i !== index))}>
              {t('app.remove')}
            </Button>
          </div>
          <div className="pair">
            <Field label={t('hours.opens')}>
              <input className="input" type="time" required value={window.opensAt} onChange={(e) => change(index, { opensAt: e.target.value })} />
            </Field>
            <Field label={t('hours.closes')} hint={crossesMidnight(window) ? t('hours.nextDay') : undefined}>
              <input className="input" type="time" required value={window.closesAt} onChange={(e) => change(index, { closesAt: e.target.value })} />
            </Field>
            <Field label={t('hours.lastSeating')}>
              <NumberInput min={0} max={1440} step={5} value={window.lastSeating} onChange={(value) => change(index, { lastSeating: value })} />
            </Field>
          </div>
          <details>
            <summary>{t('hours.more')}</summary>
            <div className="pair">
              <Field label={t('hours.slotMode')} hint={t(`hours.modeHint.${window.slotMode}`)}>
                <select className="input" value={window.slotMode} onChange={(e) => change(index, { slotMode: e.target.value })}>
                  <option value="FIXED">{t('hours.mode.FIXED')}</option>
                  <option value="FLEXIBLE">{t('hours.mode.FLEXIBLE')}</option>
                </select>
              </Field>
              <Field label={t('hours.interval')}>
                <NumberInput min={5} max={240} step={5} value={window.interval} onChange={(value) => change(index, { interval: value })} />
              </Field>
              <Field label={t('hours.pacing')} hint={t('hours.pacingHint')}>
                <NumberInput min={0} value={window.covers} onChange={(value) => change(index, { covers: value })} />
              </Field>
            </div>
            {areas.length > 1 && (
              <fieldset>
                <legend>{t('hours.areas')}</legend>
                <div className="checks">
                  {areas.map((area) => {
                    const areaId = area.id!.value
                    return (
                      <Check
                        key={areaId}
                        label={area.name}
                        checked={window.areaIds.includes(areaId)}
                        onChange={(on) => change(index, { areaIds: on ? [...window.areaIds, areaId] : window.areaIds.filter((other) => other !== areaId) })}
                      />
                    )
                  })}
                </div>
                <span className="field__hint">{t('hours.areasHint')}</span>
              </fieldset>
            )}
          </details>
        </fieldset>
      ))}
      <Button onClick={() => onChange([...windows, newWindow(windows.length === 0 ? t('hours.dinner') : '')])}>{t('hours.addService')}</Button>
    </div>
  )
}
