import axios from 'axios'
import i18n from '@/i18n'

/** An RFC 9457 problem, as the gateway sends it. `title` is the code, `detail` a sentence to show. */
export interface Problem {
  type: string
  title: string
  status: number
  detail: string
  alternatives?: string
  max?: string
  horizonDays?: string
  permission?: string
  retryAfter?: string
  field?: string
}

/** Every failure that reaches a screen is one of these. */
export class ApiError extends Error {
  constructor(
    readonly problem: Problem,
    readonly correlationId: string | null = null,
  ) {
    super(problem.detail || problem.title)
    this.name = 'ApiError'
  }

  get code(): string {
    return this.problem.title
  }

  get status(): number {
    return this.problem.status
  }

  /** Other times the server offered when the chosen one was taken. */
  get alternatives(): string[] {
    return this.problem.alternatives?.split(',').filter(Boolean) ?? []
  }
}

/** Something that went wrong before anything was sent. The sentence for [code] is in the catalogue. */
export const ownError = (code: string) => new ApiError({ type: '', title: code, status: 0, detail: '' })

export const isStatus = (failure: unknown, ...statuses: number[]): boolean =>
  failure instanceof ApiError && statuses.includes(failure.status)

export function toApiError(failure: unknown): ApiError {
  if (failure instanceof ApiError) return failure
  if (!axios.isAxiosError(failure)) {
    return new ApiError({ type: '/errors/unexpected', title: 'INTERNAL', status: 0, detail: '' })
  }
  const { response } = failure
  const correlationId = (response?.headers?.['x-correlation-id'] as string | undefined) ?? null
  const body = response?.data as Partial<Problem> | undefined
  if (response && typeof body?.title === 'string') {
    return new ApiError(
      { type: '', detail: '', ...body, title: body.title, status: body.status ?? response.status },
      correlationId,
    )
  }
  return new ApiError(
    { type: '/errors/unreachable', title: 'UNREACHABLE', status: response?.status ?? 0, detail: '' },
    correlationId,
  )
}

/** The sentence to show: the server's own when it sent one, otherwise ours for the code. */
export function messageOf(failure: unknown): string {
  const error = toApiError(failure)
  if (error.problem.detail && error.status < 500) return error.problem.detail
  return i18n.t([`errors.${error.code}`, 'errors.INTERNAL'])
}
