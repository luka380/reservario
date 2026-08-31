import { lazy, Suspense } from 'react'
import { Route, Routes } from 'react-router-dom'
import { RequirePermission, RequireSignIn } from './guards'
import { Spinner } from '@/components/ui'

/**
 * Every screen, with the permission it needs written beside it.
 *
 * The route table is the one place a reader can see the whole product and who each part is
 * for. The permissions here match the ones the gateway pre-checks and the services enforce;
 * three copies of the same rule, and only the innermost is load-bearing.
 *
 * Paths are Serbian because they are read by the people using this — `/sala` is the floor,
 * `/uprava` is management.
 */
const Landing = lazy(() => import('@/features/guest/Landing'))
const RestaurantPage = lazy(() => import('@/features/guest/RestaurantPage'))
const BookingFlow = lazy(() => import('@/features/guest/BookingFlow'))
const BookingStatus = lazy(() => import('@/features/guest/BookingStatus'))
const MyReservations = lazy(() => import('@/features/guest/MyReservations'))
const SignIn = lazy(() => import('@/features/auth/SignIn'))
const SignUp = lazy(() => import('@/features/auth/SignUp'))

const Floor = lazy(() => import('@/features/staff/Floor'))
const DayReservations = lazy(() => import('@/features/staff/DayReservations'))
const TableSession = lazy(() => import('@/features/staff/TableSession'))
const TodaySchedule = lazy(() => import('@/features/staff/TodaySchedule'))

const ManageOverview = lazy(() => import('@/features/manage/Overview'))
const FloorPlanEditor = lazy(() => import('@/features/manage/FloorPlanEditor'))
const ScheduleEditor = lazy(() => import('@/features/manage/ScheduleEditor'))
const StaffAdmin = lazy(() => import('@/features/manage/StaffAdmin'))
const MenuAdmin = lazy(() => import('@/features/manage/MenuAdmin'))
const TimelineView = lazy(() => import('@/features/manage/TimelineView'))

export function AppRoutes() {
  return (
    <Suspense fallback={<Spinner />}>
      <Routes>
        {/* Guest — public, because a restaurant nobody can see is a restaurant nobody books */}
        <Route path="/" element={<Landing />} />
        <Route path="/r/:slug" element={<RestaurantPage />} />
        <Route path="/r/:slug/rezervacija" element={<BookingFlow />} />
        <Route path="/rezervacija/:code" element={<BookingStatus />} />
        <Route path="/prijava" element={<SignIn />} />
        <Route path="/registracija" element={<SignUp />} />
        <Route
          path="/moje-rezervacije"
          element={
            <RequireSignIn>
              <MyReservations />
            </RequireSignIn>
          }
        />

        {/* Staff — the screens a shift is spent on */}
        <Route
          path="/sala/:slug"
          element={
            <RequireSignIn>
              <RequirePermission permission="reservation:read">
                <Floor />
              </RequirePermission>
            </RequireSignIn>
          }
        />
        <Route
          path="/sala/:slug/rezervacije"
          element={
            <RequireSignIn>
              <RequirePermission permission="reservation:read">
                <DayReservations />
              </RequirePermission>
            </RequireSignIn>
          }
        />
        <Route
          path="/sala/:slug/sto/:sessionId"
          element={
            <RequireSignIn>
              <RequirePermission permission="order:create">
                <TableSession />
              </RequirePermission>
            </RequireSignIn>
          }
        />
        <Route
          path="/sala/:slug/danas"
          element={
            <RequireSignIn>
              <RequirePermission permission="schedule:write:today">
                <TodaySchedule />
              </RequirePermission>
            </RequireSignIn>
          }
        />

        {/* Management */}
        <Route
          path="/uprava/:slug"
          element={
            <RequireSignIn>
              <RequirePermission permission="reservation:read">
                <ManageOverview />
              </RequirePermission>
            </RequireSignIn>
          }
        />
        <Route
          path="/uprava/:slug/sala"
          element={
            <RequireSignIn>
              <RequirePermission permission="floorplan:manage">
                <FloorPlanEditor />
              </RequirePermission>
            </RequireSignIn>
          }
        />
        <Route
          path="/uprava/:slug/raspored"
          element={
            <RequireSignIn>
              <RequirePermission permission="schedule:write:template">
                <ScheduleEditor />
              </RequirePermission>
            </RequireSignIn>
          }
        />
        <Route
          path="/uprava/:slug/osoblje"
          element={
            <RequireSignIn>
              <RequirePermission permission="staff:read">
                <StaffAdmin />
              </RequirePermission>
            </RequireSignIn>
          }
        />
        <Route
          path="/uprava/:slug/jelovnik"
          element={
            <RequireSignIn>
              <RequirePermission permission="menu:manage">
                <MenuAdmin />
              </RequirePermission>
            </RequireSignIn>
          }
        />
        <Route
          path="/uprava/:slug/istorija"
          element={
            <RequireSignIn>
              <RequirePermission permission="timeline:read">
                <TimelineView />
              </RequirePermission>
            </RequireSignIn>
          }
        />

        <Route path="*" element={<Landing />} />
      </Routes>
    </Suspense>
  )
}
