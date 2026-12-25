#pragma once

#include "CoreMinimal.h"
#include "GameFramework/GameModeBase.h"
#include "EardstapaGameMode.generated.h"

/** Starts the companion, with a viewer who looks around (Viewer.h). */
UCLASS()
class AEardstapaGameMode : public AGameModeBase
{
	GENERATED_BODY()

public:
	AEardstapaGameMode();
	virtual void BeginPlay() override;
};
