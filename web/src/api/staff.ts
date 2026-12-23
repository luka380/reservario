import type { MessageInitShape } from '@bufbuild/protobuf'
import { toBusinessDate, type IsoDate } from '@/lib/dates'
import { at, get, message, post, put, send, uuid } from './request'
import {
  AssignServerRequestSchema,
  AssignmentSchema,
  DayRosterSchema,
  ListMyShiftsResponseSchema,
  ListStaffResponseSchema,
  PlanShiftRequestSchema,
  ServiceSectionSchema,
  ShiftSchema,
  StaffMemberSchema,
  UpsertSectionRequestSchema,
  UpsertStaffRequestSchema,
} from '@/api/gen/reservario/restaurant/v1/staff_service_pb.js'
import {
  AssignRoleRequestSchema,
  FindUserRequestSchema,
  ListUsersResponseSchema,
  RevokeRoleRequestSchema,
  UserSummarySchema,
} from '@/api/gen/reservario/identity/v1/identity_service_pb.js'

export const staff = {
  list: (id: string, includeInactive: boolean) =>
    get(ListStaffResponseSchema, `/restaurants/${id}/staff`, { includeInactive: includeInactive || undefined }),
  save: (id: string, body: MessageInitShape<typeof UpsertStaffRequestSchema>) =>
    put(StaffMemberSchema, `/restaurants/${id}/staff`, message(UpsertStaffRequestSchema, body)),
  deactivate: (id: string, staffId: string) => send('delete', `/restaurants/${id}/staff/${staffId}`),

  /** One person by their exact address. There is no way to browse accounts. */
  findUser: (id: string, email: string) =>
    post(UserSummarySchema, `/restaurants/${id}/users/lookup`, message(FindUserRequestSchema, { email })),
  users: (id: string) => get(ListUsersResponseSchema, `/restaurants/${id}/users`),
  giveRole: (id: string, userId: string, roleKey: string) =>
    send('post', `/restaurants/${id}/users/roles`, message(AssignRoleRequestSchema, { userId: uuid(userId), roleKey })),
  takeRole: (id: string, userId: string, roleKey: string) =>
    send('delete', `/restaurants/${id}/users/roles`, message(RevokeRoleRequestSchema, { userId: uuid(userId), roleKey })),

  roster: (id: string, date: IsoDate) => get(DayRosterSchema, `/restaurants/${id}/roster`, { date }),
  myShifts: (id: string, from: IsoDate, to: IsoDate) =>
    get(ListMyShiftsResponseSchema, `/restaurants/${id}/shifts/mine`, { from, to }),
  planShift: (id: string, body: { staffId: string; date: IsoDate; startsAt: Date; endsAt: Date; position: string }) =>
    post(
      ShiftSchema,
      `/restaurants/${id}/shifts`,
      message(PlanShiftRequestSchema, {
        staffId: uuid(body.staffId),
        businessDate: toBusinessDate(body.date),
        startsAt: at(body.startsAt),
        endsAt: at(body.endsAt),
        position: body.position,
      }),
    ),
  publishShifts: (id: string, date: IsoDate) => send('post', `/restaurants/${id}/shifts/publish`, undefined, { date }),
  cancelShift: (id: string, shiftId: string) => send('delete', `/restaurants/${id}/shifts/${shiftId}`),

  saveSection: (id: string, body: MessageInitShape<typeof UpsertSectionRequestSchema>) =>
    put(ServiceSectionSchema, `/restaurants/${id}/sections`, message(UpsertSectionRequestSchema, body)),
  retireSection: (id: string, sectionId: string) => send('delete', `/restaurants/${id}/sections/${sectionId}`),
  assign: (id: string, body: MessageInitShape<typeof AssignServerRequestSchema>) =>
    post(AssignmentSchema, `/restaurants/${id}/assignments`, message(AssignServerRequestSchema, body)),
  unassign: (id: string, assignmentId: string) => send('delete', `/restaurants/${id}/assignments/${assignmentId}`),
}
