# Sem Pilha

Controle remoto de TV no celular Android, pela Wi-Fi. Nasceu de um controle que ficou sem pilha.

<p>
  <img src="docs/controle.png" alt="Tela do controle: ligar, volume, canal, direcional com OK e atalhos de apps" width="270">
  <img src="docs/conectar.png" alt="Tela de conexão pedindo o código mostrado na TV" width="270">
</p>

- Procura a TV na rede e conecta sozinho; na primeira vez basta digitar o código que aparece nela.
- Ligar e desligar, volume, canais, direcional, voltar, início, opções e controles de reprodução.
- Atalhos para Netflix, YouTube, Prime Video, Disney+, Globoplay e Spotify.
- Sem conta, sem anúncios e sem servidor: o celular fala direto com a TV.
- Java puro, sem bibliotecas externas. A única permissão é a de internet.

## Instalar

Precisa de Android 8.0 ou mais novo. Baixe o `sem-pilha.apk` na página de releases e siga o [passo a passo](docs/INSTALAR.md).

## TVs compatíveis

| TV | Protocolo | Situação |
| --- | --- | --- |
| Philips com Google TV | Android TV Remote v2 (portas 6466 e 6467) | testado em uma TV de 65" |
| Outras marcas com Google TV ou Android TV | Android TV Remote v2 | deve funcionar, não testado |
| Philips Android TV de 2016 em diante | JointSpace v6 (porta 1926, com PIN) | testado só com simulador |
| Philips anteriores a 2015 | JointSpace v1 (porta 1925) | testado só com simulador |

O protocolo é detectado sozinho.

## Limites

- Celular e TV precisam estar na mesma rede.
- Ligar a TV depende de ela continuar na Wi-Fi em espera. Para os modelos que desligam a rede, informe o MAC nas configurações e ative "ligar pela rede" na TV.
- Um atalho só abre o app se ele estiver instalado na TV.

## Compilar

Sem Gradle. Com o JDK 17 em `JAVA_HOME` e o Android SDK (plataforma 34 e build-tools 36.0.0) em `ANDROID_HOME`:

```powershell
powershell -ExecutionPolicy Bypass -File build.ps1
```

O APK sai em `build/sem-pilha.apk`. Na primeira execução é criada uma chave de assinatura em `%USERPROFILE%\.sempilha`; guarde-a, porque atualizações precisam ser assinadas com a mesma chave.

## Código

| Arquivo | Papel |
| --- | --- |
| `src/app/sempilha/MainActivity.java` | telas, busca na rede e pareamento |
| `src/app/sempilha/DpadView.java` | direcional em anel |
| `src/app/sempilha/TvClient.java` | detecção e comandos, incluindo JointSpace v1 e v6 |
| `src/app/sempilha/AtvRemote.java` | Android TV Remote v2 |

## Privacidade

Nada sai da sua rede. O app guarda no próprio celular o endereço da TV e a chave de pareamento.

## Créditos

- [androidtvremote2](https://github.com/tronikos/androidtvremote2), referência do protocolo Android TV Remote v2.
- [philtv-js](https://www.npmjs.com/package/philtv-js), referência do pareamento JointSpace v6.
- Fonte [Bricolage Grotesque](https://fonts.google.com/specimen/Bricolage+Grotesque), sob a [SIL Open Font License](docs/FONTE-OFL.txt).

Projeto independente, sem vínculo com Philips, Google ou os serviços citados. As marcas pertencem aos donos.

## Licença

[MIT](LICENSE)
