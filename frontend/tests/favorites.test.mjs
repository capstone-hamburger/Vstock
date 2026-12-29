import test from 'node:test';
import assert from 'node:assert/strict';
import {favoriteStocks, favoritesKey, LEGACY_FAVORITES_KEY, parseFavorites, readFavorites, toggleFavorite, writeFavorites} from '../src/lib/favorites.mjs';

function memoryStorage(initial = {}) {
  const values = new Map(Object.entries(initial));
  return {getItem: key => values.has(key) ? values.get(key) : null, setItem: (key, value) => values.set(key, String(value)), values};
}

test('저장된 값에서 양의 정수 종목 ID만 중복 없이 읽는다', () => {
  assert.deepEqual(parseFavorites('[3, 1, 3, "2", -1, 0, 1.5, null]'), [3, 1]);
  assert.deepEqual(parseFavorites('{"a":1}'), []);
  assert.deepEqual(parseFavorites('깨진 값'), []);
  assert.deepEqual(parseFavorites(null), []);
});

test('관심 종목은 회원별로 따로 저장해 다른 계정과 섞이지 않는다', () => {
  const storage = memoryStorage();
  assert.equal(writeFavorites(storage, 7, [1, 2]), true);
  assert.equal(storage.values.get(favoritesKey(7)), '[1,2]');
  assert.deepEqual(readFavorites(storage, 7), [1, 2]);
  assert.deepEqual(readFavorites(storage, 8), []);
});

test('회원별 값이 없으면 예전 키의 목록을 이어받고, 회원별 값이 생기면 그것을 쓴다', () => {
  const storage = memoryStorage({[LEGACY_FAVORITES_KEY]: '[5]'});
  assert.deepEqual(readFavorites(storage, 7), [5]);
  writeFavorites(storage, 7, []);
  assert.deepEqual(readFavorites(storage, 7), []);
});

test('저장소를 쓸 수 없으면 빈 목록으로 읽고 저장 실패를 알린다', () => {
  const broken = {getItem: () => { throw new Error('denied'); }, setItem: () => { throw new Error('quota'); }};
  assert.deepEqual(readFavorites(broken, 7), []);
  assert.equal(writeFavorites(broken, 7, [1]), false);
  assert.deepEqual(readFavorites(null, 7), []);
});

test('관심 종목을 켜고 끄고, 사라진 종목은 목록에서 뺀다', () => {
  assert.deepEqual(toggleFavorite([1, 2], 3), [1, 2, 3]);
  assert.deepEqual(toggleFavorite([1, 2, 3], 2), [1, 3]);
  const stocks = [{id: 1, name: 'A'}, {id: 3, name: 'C'}];
  assert.deepEqual(favoriteStocks([3, 9, 1], stocks).map(s => s.name), ['C', 'A']);
});
