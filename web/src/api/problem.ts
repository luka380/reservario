import axios from 'axios'

/**
 * An RFC 9457 problem detail, as the gateway sends it.
 *
 * The extra members matter more than the status: `alternatives` is what turns a taken
 * table from a dead end into a list of other times, and `permission` is what lets a
 * disabled button say which permission it wants.
 */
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
  date?: string
}

export class ApiError extends Error {
  constructor(
    readonly problem: Problem,
    readonly correlationId: string | null,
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

const FALLBACK: Problem = {
  type: '/errors/unknown',
  title: 'UNKNOWN',
  status: 0,
  detail: 'Server nije dostupan. Proverite vezu i pokušajte ponovo.',
}

/**
 * Every failure reaching the UI is an ApiError.
 *
 * A component should never have to ask whether it is holding an Axios error, a network
 * failure or a problem document — it asks for a code and a message.
 */
export function toApiError(failure: unknown): ApiError {
  if (failure instanceof ApiError) return failure
  if (!axios.isAxiosError(failure)) {
    return new ApiError({ ...FALLBACK, detail: String(failure) }, null)
  }

  const correlationId = (failure.response?.headers?.['x-correlation-id'] as string) ?? null
  const body = failure.response?.data as Partial<Problem> | undefined
  if (body && typeof body === 'object' && typeof body.title === 'string') {
    return new ApiError({ ...FALLBACK, ...body } as Problem, correlationId)
  }
  return new ApiError(
    { ...FALLBACK, status: failure.response?.status ?? 0, detail: FALLBACK.detail },
    correlationId,
  )
}
