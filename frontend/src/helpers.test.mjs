import assert from 'node:assert/strict';
import test from 'node:test';
import {route,params,orderDue,dateTime} from './helpers.ts';
test('route and customer selection',()=>{assert.deepEqual(route('#/customers/42'),['customers',42]);assert.deepEqual(route('#/bogus/x'),['stock',undefined])});
test('search keeps literal query text',()=>assert.equal(new URLSearchParams(params({q:'роза + 50%'})).get('q'),'роза + 50%'));
test('schedule uses the shop time independently of system timezone',()=>{assert.equal(orderDue('2026-12-31T09:30'),'2026-12-31T09:30:00+06:00');assert.equal(orderDue(''),null);assert.match(dateTime('2026-12-31T03:30:00Z'),/09:30/)});
