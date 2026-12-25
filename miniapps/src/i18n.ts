import locale0 from './locales/zh.json';
import locale1 from './locales/zh-Hant.json';
import locale2 from './locales/en.json';
import locale3 from './locales/de.json';
import locale4 from './locales/fr.json';
import locale5 from './locales/es.json';
import locale6 from './locales/pt-BR.json';
import locale7 from './locales/it.json';
import locale8 from './locales/ru.json';
import locale9 from './locales/ja.json';
import locale10 from './locales/ko.json';
import locale11 from './locales/nl.json';
import locale12 from './locales/pl.json';
import locale13 from './locales/sv.json';
import locale14 from './locales/tr.json';
import locale15 from './locales/uk.json';
import {host} from './host';

// The host supplies the language resolved by its product resources, not WebView's locale.
export const catalogs: Record<string, Record<string, string>> = {"zh": locale0, "zh-Hant": locale1, "en": locale2, "de": locale3, "fr": locale4, "es": locale5, "pt-BR": locale6, "it": locale7, "ru": locale8, "ja": locale9, "ko": locale10, "nl": locale11, "pl": locale12, "sv": locale13, "tr": locale14, "uk": locale15};
export let locale = 'en';
export let localServerName = false;
export async function initializeLocale() {
 const context = await host('presentation');
 locale = Object.hasOwn(catalogs, context.locale) ? context.locale : 'en';
 localServerName = context.localServerName === true;
 document.documentElement.lang = locale;
 return context;
}
export function t(key: string, args: Record<string, string | number> = {}): string {
 const text = catalogs[locale][key] ?? catalogs.en[key] ?? key;
 return text.replace(/\{(\w+)\}/g, (match, name) => String(args[name] ?? match));
}
export const number = (value:number) => new Intl.NumberFormat(locale,{maximumFractionDigits:1}).format(value);
export const dateTime = (value:number) => new Intl.DateTimeFormat(locale,{dateStyle:'medium',timeStyle:'short'}).format(value);
