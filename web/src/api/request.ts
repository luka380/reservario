import {
  create,
  toJson,
  type DescMessage,
  type JsonValue,
  type MessageInitShape,
  type MessageShape,
} from '@bufbuild/protobuf'
import { timestampFromDate, type Timestamp } from '@bufbuild/protobuf/wkt'
import { http } from './client'
import { decode } from './decode'
import { idempotent } from './idempotency'

type Params = Record<string, unknown>

/** A request body, checked against the message the server reads it as. */
export const message = <Desc extends DescMessage>(schema: Desc, init: MessageInitShape<Desc>): JsonValue =>
  toJson(schema, create(schema, init))

export const uuid = (value: string) => ({ value })
export const uuids = (values: readonly string[]) => values.map(uuid)
export const at = (instant: Date): Timestamp => timestampFromDate(instant)

export async function get<Desc extends DescMessage>(schema: Desc, url: string, params?: Params): Promise<MessageShape<Desc>> {
  return decode(schema, (await http.get(url, { params })).data)
}

export async function post<Desc extends DescMessage>(
  schema: Desc,
  url: string,
  body?: JsonValue,
  options: { key?: string; params?: Params } = {},
): Promise<MessageShape<Desc>> {
  const config = { params: options.params, ...(options.key ? idempotent(options.key) : {}) }
  return decode(schema, (await http.post(url, body ?? {}, config)).data)
}

export async function put<Desc extends DescMessage>(schema: Desc, url: string, body: JsonValue): Promise<MessageShape<Desc>> {
  return decode(schema, (await http.put(url, body)).data)
}

export async function del<Desc extends DescMessage>(schema: Desc, url: string, body?: JsonValue): Promise<MessageShape<Desc>> {
  return decode(schema, (await http.delete(url, { data: body })).data)
}

/** For calls that answer with nothing worth reading. */
export async function send(method: 'post' | 'put' | 'delete', url: string, body?: JsonValue, params?: Params): Promise<void> {
  await http.request({ method, url, data: body, params })
}
