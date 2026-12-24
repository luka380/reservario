import { ownError } from '@/api/problem'

const LARGEST_SIDE = 1600
const LARGEST_FILE = 1.9 * 1024 * 1024
const QUALITIES = [0.85, 0.7, 0.5]

/** A photo straight from a phone is far larger than any screen that will show it. */
export async function shrink(file: File): Promise<Uint8Array> {
  const picture = await createImageBitmap(file).catch(() => {
    throw ownError('NOT_A_PHOTO')
  })
  const scale = Math.min(1, LARGEST_SIDE / Math.max(picture.width, picture.height))
  const canvas = document.createElement('canvas')
  canvas.width = Math.round(picture.width * scale)
  canvas.height = Math.round(picture.height * scale)
  canvas.getContext('2d')!.drawImage(picture, 0, 0, canvas.width, canvas.height)
  picture.close()

  let smallest: Blob | null = null
  for (const quality of QUALITIES) {
    smallest = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, 'image/jpeg', quality))
    if (smallest && smallest.size <= LARGEST_FILE) break
  }
  if (!smallest) throw ownError('NOT_A_PHOTO')
  return new Uint8Array(await smallest.arrayBuffer())
}
