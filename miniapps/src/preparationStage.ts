import {t} from './i18n';

export function preparationStage(stage?:string):string {
 switch(stage){
  case 'downloading': return t('正在下载组件');
  case 'verifying': return t('component.verifying');
  case 'installing': return t('component.installing');
  default: return t('正在准备组件');
 }
}
