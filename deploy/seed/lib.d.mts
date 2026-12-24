/** Types for the browser tests, which use the same accounts and client. */

export interface Person {
  key: string
  email: string
  password: string
  displayName: string
  phone: string
}

/* eslint-disable @typescript-eslint/no-explicit-any -- answers are checked by the tests that read them */
export interface Session {
  get(path: string): Promise<any>
  post(path: string, body?: unknown, key?: true | string): Promise<any>
  put(path: string, body: unknown): Promise<any>
  signIn(): Promise<void>
  profile(): any
}

export const API: string
export const MAIL: string
export const TIMEZONE: string
export const PEOPLE: Record<'owner' | 'manager' | 'host' | 'server' | 'server2' | 'bartender' | 'guest', Person>
export function as(person: Pick<Person, 'email' | 'password'>): Session
export function id(thing: any): string
export function day(ahead?: number): string
export function dateParts(iso: string): { year: number; month: number; day: number }
export function clock(instant: string): string
