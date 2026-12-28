<div align="center">

<img src="logo.svg" width="120" alt="Logo da Agaleria">

# Agaleria

**Galeria de fotos e vídeos para Android, 100% offline e sem rastreio.**

![Licença GPL-3.0](https://img.shields.io/badge/licen%C3%A7a-GPL--3.0-blue)
![Android](https://img.shields.io/badge/Android-8.0%2B-green)
![Sem internet](https://img.shields.io/badge/sem%20internet-offline-orange)
![Sem rastreio](https://img.shields.io/badge/sem%20rastreio-privacidade-brightgreen)

</div>

---

A **Agaleria** é uma galeria de fotos e vídeos para Android que funciona **sem internet**: o aplicativo não tem permissão de rede, não tem conta, não tem anúncios e não rastreia você. Ele pede acesso **só às suas fotos e vídeos**, nunca a todos os arquivos. Suas fotos ficam só no seu celular.

## ✨ Recursos

- 🖼️ Grade de fotos e vídeos, com pinça para mudar o tamanho das miniaturas
- 👆 Tela cheia deslizando entre as fotos, com zoom de pinça e toque duplo
- 📚 Álbuns e coleções — as coleções organizam só dentro do aplicativo, sem mexer nas pastas do celular
- ⭐ Recentes e Favoritos sempre à mão
- 🔐 Álbum privado para esconder fotos da galeria principal
- 🗑️ Lixeira, para recuperar o que foi apagado sem querer
- 🔎 Busca por nome de arquivo
- ℹ️ Informações da foto, com edição de nome e data
- ✏️ Editor básico de foto: corte, desenho e girar
- 🎬 Estúdio para editar vídeos

## 🔒 Privacidade

- **Sem permissão de INTERNET** no manifesto: o Android impede o aplicativo de acessar a rede.
- Sem conta, sem anúncios, sem rastreio, sem coleta de dados.
- Permissão só de fotos e vídeos: a Agaleria não enxerga o resto dos seus arquivos.

## 📲 Como instalar

Por enquanto, a instalação é pelo APK por fora das lojas:

1. Baixe o APK mais recente na aba **Releases** deste repositório (versão atual: **v1.3**).
2. Permita a instalação de aplicativos de fontes desconhecidas, se o Android pedir.
3. Instale e conceda o acesso às fotos e vídeos quando o aplicativo pedir.

> A publicação no F-Droid está nos planos. Quando entrar, a instalação e as atualizações serão por lá.

**SHA-256 do APK v1.3:** `214ab3aa2f045ff314b296c0444177f6a7a91e812022adda8e52b7b0fabeafcc`

## 🛠️ Como compilar

Requer **JDK 17** e **Android SDK** (platform 34). Com Gradle:

```bash
gradle assembleRelease
```

O APK de release sai sem assinatura; assine com a sua chave para distribuir.

## 📄 Licença

Este projeto é livre, sob a licença [GPL-3.0](LICENSE). Você pode usar, estudar, modificar e compartilhar, mantendo a mesma licença.
