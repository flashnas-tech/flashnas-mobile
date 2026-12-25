// Scoped to the camera mini-app so other signed mini-app bundles keep their contents.
const copy: Record<string, string[]> = {
 zh:['修改地址','摄像头 IP 地址','查看画面','无法获取画面，请核对 IP 地址。','保存未确认，请重新查看画面。'],
 'zh-Hant':['修改位址','攝影機 IP 位址','查看畫面','無法取得畫面，請核對 IP 位址。','尚未確認儲存，請重新查看畫面。'],
 en:['Change address','Camera IP address','Preview camera','No picture. Check the IP address.','Save not confirmed. Preview the camera again.'],
 de:['Adresse ändern','IP-Adresse der Kamera','Kamerabild prüfen','Kein Bild. Prüfe die IP-Adresse.','Speichern nicht bestätigt. Prüfe das Kamerabild erneut.'],
 fr:['Modifier l’adresse','Adresse IP de la caméra','Voir l’image','Aucune image. Vérifiez l’adresse IP.','Enregistrement non confirmé. Vérifiez à nouveau l’image.'],
 es:['Cambiar dirección','Dirección IP de la cámara','Ver imagen','Sin imagen. Comprueba la dirección IP.','No se ha confirmado el cambio. Vuelve a ver la imagen.'],
 'pt-BR':['Alterar endereço','Endereço IP da câmera','Ver imagem','Sem imagem. Confira o endereço IP.','Alteração não confirmada. Confira a imagem novamente.'],
 it:['Modifica indirizzo','Indirizzo IP della videocamera','Mostra immagine','Nessuna immagine. Controlla l’indirizzo IP.','Salvataggio non confermato. Controlla di nuovo l’immagine.'],
 ru:['Изменить адрес','IP-адрес камеры','Посмотреть изображение','Нет изображения. Проверьте IP-адрес.','Сохранение не подтверждено. Проверьте изображение ещё раз.'],
 ja:['アドレスを変更','カメラの IP アドレス','映像を確認','映像を取得できません。IP アドレスを確認してください。','保存を確認できません。もう一度映像を確認してください。'],
 ko:['주소 변경','카메라 IP 주소','화면 확인','화면을 불러올 수 없습니다. IP 주소를 확인하세요.','저장을 확인할 수 없습니다. 화면을 다시 확인하세요.']
};
export function cameraAddressLabels(locale: string) {
 const [title,host,preview,previewError,saveError] = copy[locale] ?? copy.en;
 return {title,host,preview,previewError,saveError};
}
