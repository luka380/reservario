import { lazy, Suspense, type ComponentType } from 'react'
import { Route, Routes } from 'react-router-dom'
import { ErrorBoundary } from '@/components/ErrorBoundary'
import { Spinner } from '@/components/ui'
import { Needs, PAGES, RequireSignIn, Workplace, type PageKey } from './Workplace'

const Landing = lazy(() => import('@/features/guest/Landing'))
const RestaurantPage = lazy(() => import('@/features/guest/RestaurantPage'))
const BookingFlow = lazy(() => import('@/features/guest/BookingFlow'))
const FindBooking = lazy(() => import('@/features/guest/FindBooking'))
const BookingStatus = lazy(() => import('@/features/guest/BookingStatus'))
const MyReservations = lazy(() => import('@/features/guest/MyReservations'))
const NotFound = lazy(() => import('@/features/guest/NotFound'))

const SignIn = lazy(() => import('@/features/auth/SignIn'))
const SignUp = lazy(() => import('@/features/auth/SignUp'))
const ForgottenPassword = lazy(() => import('@/features/auth/ForgottenPassword'))
const NewPassword = lazy(() => import('@/features/auth/NewPassword'))
const VerifyEmail = lazy(() => import('@/features/auth/VerifyEmail'))
const Account = lazy(() => import('@/features/auth/Account'))

const MyRestaurants = lazy(() => import('@/features/work/MyRestaurants'))
const NewRestaurant = lazy(() => import('@/features/work/NewRestaurant'))
const MyShifts = lazy(() => import('@/features/work/MyShifts'))

const TableSession = lazy(() => import('@/features/staff/TableSession'))

/** The page behind each entry of PAGES, which is also where its permission is written. */
const SCREENS: Record<PageKey, ComponentType> = {
  floor: lazy(() => import('@/features/staff/Floor')),
  bookings: lazy(() => import('@/features/staff/DayBookings')),
  guests: lazy(() => import('@/features/staff/GuestBook')),
  receipts: lazy(() => import('@/features/staff/Receipts')),
  today: lazy(() => import('@/features/staff/Today')),
  overview: lazy(() => import('@/features/manage/Overview')),
  schedule: lazy(() => import('@/features/manage/schedule/Schedule')),
  floorPlan: lazy(() => import('@/features/manage/floor/FloorPlanEditor')),
  menu: lazy(() => import('@/features/manage/menu/MenuAdmin')),
  staff: lazy(() => import('@/features/manage/staff/StaffAdmin')),
  history: lazy(() => import('@/features/manage/History')),
  settings: lazy(() => import('@/features/manage/Settings')),
}

const pagesOf = (area: 'sala' | 'uprava') =>
  (Object.keys(PAGES) as PageKey[])
    .filter((key) => PAGES[key].area === area)
    .map((key) => {
      const { path, permission } = PAGES[key]
      const Screen = SCREENS[key]
      const element = (
        <Needs permission={permission}>
          <Screen />
        </Needs>
      )
      return path === '' ? <Route key={key} index element={element} /> : <Route key={key} path={path} element={element} />
    })

export function AppRoutes() {
  return (
    <ErrorBoundary>
      <Suspense fallback={<Spinner />}>
        <Routes>
          <Route path="/" element={<Landing />} />
          <Route path="/r/:slug" element={<RestaurantPage />} />
          <Route path="/r/:slug/rezervacija" element={<BookingFlow />} />
          <Route path="/rezervacija" element={<FindBooking />} />
          <Route path="/rezervacija/:code" element={<BookingStatus />} />

          <Route path="/prijava" element={<SignIn />} />
          <Route path="/registracija" element={<SignUp />} />
          <Route path="/zaboravljena-lozinka" element={<ForgottenPassword />} />
          <Route path="/nova-lozinka" element={<NewPassword />} />
          <Route path="/potvrda-emaila" element={<VerifyEmail />} />

          <Route path="/moje-rezervacije" element={<RequireSignIn children={<MyReservations />} />} />
          <Route path="/nalog" element={<RequireSignIn children={<Account />} />} />
          <Route path="/moji-restorani" element={<RequireSignIn children={<MyRestaurants />} />} />
          <Route path="/novi-restoran" element={<RequireSignIn children={<NewRestaurant />} />} />
          <Route path="/moje-smene" element={<RequireSignIn children={<MyShifts />} />} />
          <Route path="/sala" element={<RequireSignIn children={<MyRestaurants />} />} />
          <Route path="/uprava" element={<RequireSignIn children={<MyRestaurants />} />} />

          <Route path="/sala/:slug" element={<RequireSignIn children={<Workplace area="sala" />} />}>
            {pagesOf('sala')}
            <Route path="sto/:sessionId" element={<Needs permission="order:create" children={<TableSession />} />} />
            <Route path="*" element={<NotFound />} />
          </Route>
          <Route path="/uprava/:slug" element={<RequireSignIn children={<Workplace area="uprava" />} />}>
            {pagesOf('uprava')}
            <Route path="*" element={<NotFound />} />
          </Route>

          <Route path="*" element={<NotFound />} />
        </Routes>
      </Suspense>
    </ErrorBoundary>
  )
}
