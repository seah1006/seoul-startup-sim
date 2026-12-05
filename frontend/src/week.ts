const dayMs = 86400000;
export function weekDates(now = new Date()) {
  const kst = new Date(now.getTime() + 9 * 3600000);
  const monday = kst.getTime() - ((kst.getUTCDay() + 6) % 7) * dayMs;
  return Array.from({ length: 4 }, (_, i) =>
    new Date(monday - i * 7 * dayMs).toISOString().slice(0, 10),
  );
}
export function weekLabel(week: string) {
  const [, month, day] = week.split('-').map(Number);
  return `${month}월 ${Math.ceil(day / 7)}주차`;
}
