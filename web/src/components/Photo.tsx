import { useQuery } from '@tanstack/react-query'
import { restaurants } from '@/api/restaurants'

const readAsUrl = (blob: Blob): Promise<string> =>
  new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve(reader.result as string)
    reader.onerror = () => reject(new Error('unreadable photo'))
    reader.readAsDataURL(blob)
  })

/** Fetched rather than linked to, because a draft's photos are only for those signed in to it. */
export function Photo({
  restaurantId,
  photoId,
  caption,
  cover,
}: {
  restaurantId: string
  photoId: string
  caption: string
  cover?: boolean
}) {
  const { data: source } = useQuery({
    queryKey: ['photo', restaurantId, photoId],
    staleTime: Infinity,
    queryFn: async () => readAsUrl(await restaurants.photo(restaurantId, photoId)),
  })
  const className = `photo${cover ? ' photo--cover' : ''}`
  return source ? <img className={className} src={source} alt={caption} /> : <div className={className} />
}
