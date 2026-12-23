import type { MessageInitShape } from '@bufbuild/protobuf'
import type { IsoDate } from '@/lib/dates'
import { del, get, message, post, put, send } from './request'
import {
  BusinessDaySchema,
  EditTodayRequestSchema,
  ListBusinessDaysResponseSchema,
  ListPlansResponseSchema,
  MaterializeResponseSchema,
  OverrideBusinessDayRequestSchema,
  PreviewDaysRequestSchema,
  PreviewDaysResponseSchema,
  SchedulePlanSchema,
  ScheduleRuleSchema,
  SetTurnTimesRequestSchema,
  TurnTimesSchema,
  UpsertPlanRequestSchema,
  UpsertRuleRequestSchema,
} from '@/api/gen/reservario/restaurant/v1/schedule_service_pb.js'

export const schedules = {
  plans: (id: string) => get(ListPlansResponseSchema, `/restaurants/${id}/schedule/plans`),
  savePlan: (id: string, body: MessageInitShape<typeof UpsertPlanRequestSchema>) =>
    put(SchedulePlanSchema, `/restaurants/${id}/schedule/plans`, message(UpsertPlanRequestSchema, body)),
  saveRule: (id: string, planId: string, body: MessageInitShape<typeof UpsertRuleRequestSchema>) =>
    put(ScheduleRuleSchema, `/restaurants/${id}/schedule/plans/${planId}/rules`, message(UpsertRuleRequestSchema, body)),
  deleteRule: (id: string, ruleId: string) => send('delete', `/restaurants/${id}/schedule/rules/${ruleId}`),

  turnTimes: (id: string) => get(TurnTimesSchema, `/restaurants/${id}/schedule/turn-times`),
  saveTurnTimes: (id: string, bands: { minParty: number; maxParty: number; minutes: number }[]) =>
    send('put', `/restaurants/${id}/schedule/turn-times`, message(SetTurnTimesRequestSchema, { bands })),

  /** What the rules would make of the coming days, with one more change on top if there is one. */
  preview: (id: string, body: MessageInitShape<typeof PreviewDaysRequestSchema>) =>
    post(PreviewDaysResponseSchema, `/restaurants/${id}/schedule/preview`, message(PreviewDaysRequestSchema, body)),
  publish: (id: string, days: number) =>
    post(MaterializeResponseSchema, `/restaurants/${id}/schedule/materialize`, undefined, { params: { days } }),

  days: (id: string, from: IsoDate, to: IsoDate) =>
    get(ListBusinessDaysResponseSchema, `/restaurants/${id}/days`, { from, to }),
  override: (id: string, date: IsoDate, body: MessageInitShape<typeof OverrideBusinessDayRequestSchema>) =>
    post(BusinessDaySchema, `/restaurants/${id}/days/${date}/override`, message(OverrideBusinessDayRequestSchema, body)),
  reset: (id: string, date: IsoDate) => del(BusinessDaySchema, `/restaurants/${id}/days/${date}/override`),
  editToday: (id: string, body: MessageInitShape<typeof EditTodayRequestSchema>) =>
    post(BusinessDaySchema, `/restaurants/${id}/days/today`, message(EditTodayRequestSchema, body)),
}
