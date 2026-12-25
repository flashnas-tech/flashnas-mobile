import {locale,t} from './i18n';

export type RecordingResult = {
 state:string; received?:number; total?:number; location?:string; inApp?:boolean;
};

// Keep recording-specific text inside the NVR bundle.
const captions:Record<string,readonly [string,string,string,string,string,string]>={
 zh:['已保存到「{location}」','打开','本机文件已移走或删除，可重新下载','应用内下载','列表','网格'],
 'zh-Hant':['已儲存至「{location}」','開啟','本機檔案已移動或刪除，可重新下載','應用程式內下載','列表','格狀檢視'],
 en:['Saved to “{location}”','Open','Local file moved or deleted. Download again.','In-app downloads','List view','Grid view'],
 de:['In „{location}“ gespeichert','Öffnen','Lokale Datei verschoben oder gelöscht. Erneut herunterladen.','Downloads in der App','Liste','Raster'],
 fr:['Enregistré dans « {location} »','Ouvrir','Fichier déplacé ou supprimé. Téléchargez-le à nouveau.','Téléchargements de l’application','Liste','Grille'],
 es:['Guardado en «{location}»','Abrir','Archivo movido o eliminado. Vuelve a descargarlo.','Descargas de la aplicación','Lista','Cuadrícula'],
 'pt-BR':['Salvo em “{location}”','Abrir','Arquivo movido ou excluído. Baixe novamente.','Downloads no app','Lista','Grade'],
 it:['Salvato in “{location}”','Apri','File spostato o eliminato. Scaricalo di nuovo.','Download nell’app','Elenco','Griglia'],
 ru:['Сохранено в «{location}»','Открыть','Файл перемещён или удалён. Скачайте снова.','Загрузки в приложении','Список','Сетка'],
 ja:['「{location}」に保存しました','開く','ファイルが移動または削除されました。もう一度ダウンロードしてください。','アプリ内のダウンロード','リスト表示','グリッド表示'],
 ko:['‘{location}’에 저장됨','열기','파일이 이동되거나 삭제되었습니다. 다시 다운로드하세요.','앱 내 다운로드','목록 보기','격자 보기'],
 nl:['Opgeslagen in ‘{location}’','Openen','Bestand verplaatst of verwijderd. Download het opnieuw.','Downloads in de app','Lijst','Raster'],
 pl:['Zapisano w „{location}”','Otwórz','Plik przeniesiono lub usunięto. Pobierz ponownie.','Pobrane w aplikacji','Lista','Siatka'],
 sv:['Sparad i ”{location}”','Öppna','Filen har flyttats eller tagits bort. Hämta den igen.','Hämtningar i appen','Lista','Rutnät'],
 tr:['“{location}” konumuna kaydedildi','Aç','Dosya taşındı veya silindi. Yeniden indirin.','Uygulama içi indirmeler','Liste','Izgara'],
 uk:['Збережено в «{location}»','Відкрити','Файл переміщено чи видалено. Завантажте знову.','Завантаження в застосунку','Список','Сітка']
};
const text=()=>captions[locale]??captions.en;
export const replayAction=(index:0|1)=>text()[index===0?4:5];
export const openCaption=()=>text()[1];
export function downloadPercent(result?:RecordingResult){
 const {received,total}=result??{};
 if(result?.state!=='RUNNING'||typeof received!=='number'||typeof total!=='number'||
    !Number.isFinite(received)||!Number.isFinite(total)||total<=0||received<0||received>total)return null;
 return Math.floor(received*100/total);
}
export function downloadCaption(state:string,result?:RecordingResult) {
 switch(state){
  case 'SUCCEEDED': {
   const location=result?.inApp?text()[3]:result?.location;
   return location?text()[0].replace('{location}',()=>location):t('已保存');
  }
  case 'MISSING': return text()[2];
  case 'UNAVAILABLE': return t('暂时无法获取，请重试');
  case 'QUEUED': case 'ACCEPTED': return t('等待执行');
  case 'RUNNING': {
   const percent=downloadPercent(result);
   return t('下载中')+(percent===null?'':' '+percent+'%');
  }
  case 'WAITING_NETWORK': case 'RETRY_SCHEDULED': return t('等待连接');
  case 'FAILED': case 'ORPHANED': return t('下载未完成，请重试');
  case 'CANCELLED': return t('已取消');
  default: return t('已暂停');
 }
}
