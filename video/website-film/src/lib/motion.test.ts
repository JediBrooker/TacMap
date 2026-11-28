import {expect, test} from 'vitest';
import {layoutFor, teamLayoutFor} from './layout';
import {cutKick, edgeFade, kicked, loopSeamOpacity, pairPoses, phonePose, pushIn} from './motion';

const L = layoutFor('wide');

test('rest pose mid-shot', () => {
  const p = phonePose(75, 150, 'left', 'right', 'left', layoutFor('wide'));
  expect(Math.abs(p.rotateY)).toBeLessThanOrEqual(8); expect(Math.abs(p.rotateX)).toBeLessThanOrEqual(6);
});

test('edge-on at boundaries', () => {
  expect(phonePose(0, 150, 'left', 'right', 'left', L).rotateY).toBeCloseTo(-90);
  expect(phonePose(149, 150, 'left', 'right', 'left', L).rotateY).toBeCloseTo(90, 0);
});

test('first shot fades in instead of turning', () =>
  expect(phonePose(0, 180, null, 'left', 'right', L).rotateY).toBeGreaterThan(-90));

test('deterministic', () => expect(phonePose(40, 150, 'left', 'right', 'left', L)).toEqual(phonePose(40, 150, 'left', 'right', 'left', L)));

test('outgoing and incoming phones meet at the same place', () => {
  const out = phonePose(179, 180, null, 'left', 'right', L);
  const inc = phonePose(0, 150, 'left', 'right', 'left', L);
  expect(out.x).toBeCloseTo(inc.x, 0);
  expect(out.y).toBeCloseTo(inc.y, 0);
  expect(out.scale).toBeCloseTo(inc.scale, 2);
});

test('push-in reaches target and returns', () => {
  const p = [{at: 1, hold: 1, rect: [0.35, 0.05, 0.3, 0.1] as [number, number, number, number]}];
  expect(pushIn(29, 30, p).scale).toBe(1);
  expect(pushIn(30 + 18, 30, p)).toMatchObject({scale: 2.4, originX: 0.5, originY: 0.1});
  expect(pushIn(30 + 18 + 30 + 18, 30, p).scale).toBe(1);
});

test('kick only around cuts', () => {
  expect(cutKick(60, 30, [2])).not.toEqual({rotateY: 0, scale: 1});
  expect(cutKick(50, 30, [2])).toEqual({rotateY: 0, scale: 1});
});

test('team phones sit together while edge-on and spread apart as they face the viewer', () => {
  for (const k of ['wide', 'tall'] as const) {
    const S = layoutFor(k);
    const T = teamLayoutFor(k);
    const edge = phonePose(0, 180, 'left', 'center', 'right', S);
    const [a, b] = pairPoses(edge, T, S);
    expect(a).toEqual({...edge, x: a.x, y: a.y});
    expect(a.x).toBeCloseTo(edge.x, 6); expect(a.y).toBeCloseTo(edge.y, 6);
    expect(b.x).toBeCloseTo(edge.x, 6); expect(b.y).toBeCloseTo(edge.y, 6);

    const facing = {...phonePose(90, 180, 'left', 'center', 'right', S), rotateY: 0};
    const [l, r] = pairPoses(facing, T, S);
    expect(l.x).toBeCloseTo(facing.x - T.offsetX, 6);
    expect(r.x).toBeCloseTo(facing.x + T.offsetX, 6);
    expect(l.y).toBeCloseTo(facing.y + T.phoneY - S.phoneY, 6);
    expect(r.y).toBeCloseTo(l.y, 6);
    expect(l.rotateY).toBe(0); expect(r.scale).toBe(facing.scale);
  }
});

test('team phones meet the neighbouring single phones edge-on', () => {
  const T = teamLayoutFor('wide');
  const before = phonePose(119, 120, 'right', 'left', 'center', L);
  const after = phonePose(0, 120, 'center', 'right', 'left', L);
  for (const p of pairPoses(phonePose(0, 180, 'left', 'center', 'right', L), T, L)) {
    expect(p.x).toBeCloseTo(before.x, 0); expect(p.y).toBeCloseTo(before.y, 0);
  }
  for (const p of pairPoses(phonePose(179, 180, 'left', 'center', 'right', L), T, L)) {
    expect(p.x).toBeCloseTo(after.x, 0); expect(p.y).toBeCloseTo(after.y, 0);
  }
});

test('kicked adds the cut kick to a pose', () => {
  const p = phonePose(60, 150, 'left', 'right', 'left', L);
  const k = cutKick(61, 30, [2]);
  expect(kicked(p, 61, 30, [2])).toEqual({...p, rotateY: p.rotateY + k.rotateY, scale: p.scale * k.scale});
  expect(kicked(p, 30, 30, [2])).toEqual(p);
});

test('a shot fades only on a side with no neighbour', () => {
  expect(edgeFade(0, 150, 'left', 'right')).toBe(1);
  expect(edgeFade(149, 150, 'left', 'right')).toBe(1);
  expect(edgeFade(0, 150, null, 'right')).toBe(0);
  expect(edgeFade(15, 150, null, 'right')).toBe(1);
  expect(edgeFade(149, 150, 'left', null)).toBe(0);
  expect(edgeFade(134, 150, 'left', null)).toBe(1);
  expect(edgeFade(141, 150, 'left', null)).toBeCloseTo(8 / 15);
});

test('the film starts and ends on solid void for a seamless loop', () => {
  const total = 1440;
  expect(loopSeamOpacity(0, total)).toBe(1);
  expect(loopSeamOpacity(total - 1, total)).toBe(1);
  for (let f = 1; f < 12; f++) {
    expect(loopSeamOpacity(f, total)).toBeLessThan(loopSeamOpacity(f - 1, total));
    expect(loopSeamOpacity(f, total)).toBeGreaterThan(0);
  }
  for (const f of [12, 100, 700, total - 21]) expect(loopSeamOpacity(f, total)).toBe(0);
  for (let f = total - 20; f < total; f++) {
    expect(loopSeamOpacity(f, total)).toBeGreaterThan(loopSeamOpacity(f - 1, total));
  }
});
