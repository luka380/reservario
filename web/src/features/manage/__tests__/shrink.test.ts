import { afterEach, expect, it, vi } from 'vitest'
import { messageOf } from '@/api/problem'
import { shrink } from '../shrink'

afterEach(() => vi.unstubAllGlobals())

it('says that a file is not a photo, and not that we are broken', async () => {
  vi.stubGlobal('createImageBitmap', () => Promise.reject(new DOMException('The source image could not be decoded.')))

  const failure: unknown = await shrink(new File(['%PDF'], 'meni.pdf')).catch((error: unknown) => error)

  expect(messageOf(failure)).toBe('Ova datoteka ne može da se otvori kao slika. Izaberite JPEG, PNG ili WebP.')
})
