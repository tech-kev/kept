// Fork tech-kev (SOF-106): jährliche Erinnerungen wie in Google Keep.
const test = require('node:test');
const assert = require('node:assert/strict');
const { nextRepeatDueAt } = require('./reminder-recurrence');

test('jährlich: gleicher Tag und gleiche Uhrzeit im nächsten Jahr', () => {
  assert.equal(nextRepeatDueAt('2026-12-08T07:00:00.000Z', { type: 'yearly' }, 'Europe/Berlin', Date.parse('2026-12-08T07:00:01.000Z')),
    '2027-12-08T07:00:00.000Z');
});

test('jährlich: 29. Februar wird in anderen Jahren zum 28. und kehrt im Schaltjahr zurück', () => {
  const anchor = '2028-02-29T08:00:00.000Z';
  const first = nextRepeatDueAt(anchor, { type: 'yearly' }, 'UTC', Date.parse('2028-02-29T09:00:00.000Z'), anchor);
  assert.equal(first, '2029-02-28T08:00:00.000Z');
  assert.equal(nextRepeatDueAt('2031-02-28T08:00:00.000Z', { type: 'yearly' }, 'UTC', Date.parse('2031-03-01T00:00:00.000Z'), anchor),
    '2032-02-29T08:00:00.000Z');
});

test('jährlich: verpasste Jahre werden übersprungen', () => {
  assert.equal(nextRepeatDueAt('2020-06-01T10:00:00.000Z', { type: 'yearly' }, 'UTC', Date.parse('2026-12-07T00:00:00.000Z')),
    '2027-06-01T10:00:00.000Z');
});

// Fork tech-kev: Uhrzeit vom Anker auch bei täglich, sonst bliebe 03:30 nach der Sommerzeit-Lücke.
test('täglich: nach der Sommerzeit-Lücke wieder zur Uhrzeit des Ankers', () => {
  assert.equal(nextRepeatDueAt('2026-03-29T01:30:00.000Z', { type: 'daily' }, 'Europe/Berlin', Date.parse('2026-03-29T02:00:00.000Z'), '2026-03-28T01:30:00.000Z'),
    '2026-03-30T00:30:00.000Z');
});
