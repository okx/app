/**
 * Compute elapsed billing periods to check a cached `nextChargeAt` against
 * the on-chain schedule. Calendar months have variable lengths.
 *
 * Returns `0` when the subscription has not yet started — callers treat this
 * as a special "pre-start" state.
 */

const PERIOD_MODE_CALENDAR_MONTH = 1;

/**
 * Compute the real elapsed period count at `nowSec`, NOT clamped to
 * `maxPeriods`. Period 1 is the first chargeable period; `0` means
 * pre-start (subscription not yet effective).
 */
export function computeElapsedPeriods(
  periodMode: number,
  startAt: number,
  billingAnchorAt: number,
  periodSec: number,
  nowSec: number,
): number {
  if (nowSec < startAt) return 0;
  if (periodMode === PERIOD_MODE_CALENDAR_MONTH) {
    const anchor = billingAnchorAt > 0 ? billingAnchorAt : startAt;
    const startOffset = elapsedCalendarMonths(anchor, startAt);
    return elapsedCalendarMonths(anchor, nowSec) - startOffset + 1;
  }
  if (periodSec <= 0) return 0;
  return Math.floor((nowSec - startAt) / periodSec) + 1;
}

/**
 * Number of calendar-month boundaries crossed between `anchorSec` (exclusive)
 * and `tsSec` (inclusive). Each boundary is `addCalendarMonths(anchor, n)`
 * for n=1,2,…, with month-end truncation (1/31 + 1m → 2/28/29).
 */
export function elapsedCalendarMonths(anchorSec: number, tsSec: number): number {
  if (tsSec <= anchorSec) return 0;
  const anchor = new Date(anchorSec * 1000);
  const ts = new Date(tsSec * 1000);
  let diff =
    (ts.getUTCFullYear() - anchor.getUTCFullYear()) * 12 + (ts.getUTCMonth() - anchor.getUTCMonth());
  if (diff < 0) return 0;
  if (addCalendarMonths(anchorSec, diff) > tsSec) diff--;
  return Math.max(diff, 0);
}

/**
 * Add `n` calendar months to `anchorSec`, keeping the anchor's day-of-month
 * but truncating to month-end when overflowing (1/31 + 1m → 2/28 or 2/29).
 * Returned timestamp preserves the anchor's hour / minute / second / ms in UTC.
 */
export function addCalendarMonths(anchorSec: number, n: number): number {
  const anchor = new Date(anchorSec * 1000);
  const targetYear = anchor.getUTCFullYear() + Math.floor((anchor.getUTCMonth() + n) / 12);
  const targetMonth = (((anchor.getUTCMonth() + n) % 12) + 12) % 12;
  const daysInTargetMonth = new Date(Date.UTC(targetYear, targetMonth + 1, 0)).getUTCDate();
  const day = Math.min(anchor.getUTCDate(), daysInTargetMonth);
  const ts = Date.UTC(
    targetYear,
    targetMonth,
    day,
    anchor.getUTCHours(),
    anchor.getUTCMinutes(),
    anchor.getUTCSeconds(),
    anchor.getUTCMilliseconds(),
  );
  return Math.floor(ts / 1000);
}

/** `periodMode` wire string → the numeric code `computeElapsedPeriods` expects. */
export function periodModeToNumber(periodMode: "fixed_seconds" | "calendar_month"): number {
  return periodMode === "calendar_month" ? PERIOD_MODE_CALENDAR_MONTH : 0;
}

/**
 * Next chargeable boundary (Unix seconds) strictly after `lastChargedAt`,
 * given the subscription's billing parameters. For `calendar_month`, this
 * correctly steps by variable month lengths instead of a fixed `periodSec`.
 */
export function nextChargeAtAfter(
  periodMode: "fixed_seconds" | "calendar_month",
  startAt: number,
  billingAnchorAt: number,
  periodSec: number,
  lastChargedAt: number,
): number {
  if (periodMode === "calendar_month") {
    const anchor = billingAnchorAt > 0 ? billingAnchorAt : startAt;
    const elapsed = elapsedCalendarMonths(anchor, lastChargedAt);
    return addCalendarMonths(anchor, elapsed + 1);
  }
  return lastChargedAt + periodSec;
}
