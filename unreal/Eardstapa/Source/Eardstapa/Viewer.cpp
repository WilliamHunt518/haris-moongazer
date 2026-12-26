#include "Viewer.h"

#include "Camera/PlayerCameraManager.h"
#include "Cockpit.h"
#include "Components/StaticMeshComponent.h"
#include "Engine/Canvas.h"
#include "Engine/Engine.h"
#include "GameFramework/PlayerController.h"
#include "Misc/CommandLine.h"
#include "Misc/Parse.h"
#include "Place.h"
#include "Vehicle.h"

DEFINE_LOG_CATEGORY_STATIC(LogHarisView, Log, All);

namespace
{
	const TCHAR* const Views[] = { TEXT("around"), TEXT("chase"), TEXT("cockpit"), TEXT("nose"), TEXT("down") };
}

AViewer::AViewer(const FObjectInitializer& Initializer) : Super(Initializer)
{
	bAddDefaultMovementBindings = false; // the engine's own would turn the view whenever the mouse moves
}

void AViewer::BeginPlay()
{
	Super::BeginPlay();
	FParse::Value(FCommandLine::Get(), TEXT("Follow="), Follow);
	FParse::Value(FCommandLine::Get(), TEXT("Distance="), Distance);
	bTaken = !Follow.IsEmpty();
	FString Start, Film;
	FParse::Value(FCommandLine::Get(), TEXT("View="), Start);
	for (int32 I = 0; I < UE_ARRAY_COUNT(Views); ++I)
	{
		View = Start == Views[I] ? I : View;
	}
	bHint = !FParse::Value(FCommandLine::Get(), TEXT("Film="), Film);
	Began = FPlatformTime::Seconds();
}

void AViewer::Look(double Seconds, const TMap<FString, TObjectPtr<AVehicle>>& Vehicles, const APlace* Place)
{
	APlayerController* Player = GetController<APlayerController>();
	if (!Player)
	{
		return;
	}
	if (!bCursor)
	{
		// To click with. It goes away while a button is held, when moving the mouse turns the view
		Player->SetShowMouseCursor(true);
		Player->SetInputMode(FInputModeGameAndUI());
		bCursor = true;
	}
	if (Player->WasInputKeyJustPressed(EKeys::H))
	{
		bHelp = !bHelp;
		bHint = false;
	}
	Choose(*Player, Vehicles);

	double Right = 0, Up = 0;
	if (Player->IsInputKeyDown(EKeys::RightMouseButton))
	{
		Player->GetInputMouseDelta(Right, Up);
		// The engine gives 0.07 for each step of the mouse, about a pixel. This makes it 0.15 degrees
		Right *= 0.15 / 0.07;
		Up *= 0.15 / 0.07;
	}
	const int32 Closer = Player->WasInputKeyJustPressed(EKeys::MouseScrollUp) - Player->WasInputKeyJustPressed(EKeys::MouseScrollDown);
	FVector Eye = GetActorLocation();
	FRotator Way = Player->GetControlRotation().GetNormalized();

	const TObjectPtr<AVehicle>* Vehicle = Vehicles.Find(Follow);
	if (Vehicle && Player->WasInputKeyJustPressed(EKeys::P))
	{
		View = (View + 1) % UE_ARRAY_COUNT(Views);
		Turn = FSeat::FTurn();
	}
	const bool bAboard = Vehicle && View > 0, bInside = bAboard && FSeat::Named(Views[View]) == EView::Cockpit && (*Vehicle)->IsCrewed();
	Player->HiddenActors.Empty();
	Player->HiddenPrimitiveComponents.Empty();
	if (Cockpit && (!bInside || !Cockpit->Suits(**Vehicle)))
	{
		Cockpit->Destroy();
		Cockpit = nullptr;
	}
	if (!bAboard && Player->PlayerCameraManager)
	{
		Player->PlayerCameraManager->UnlockFOV();
		Way.Roll = 0;
	}
	if (bAboard)
	{
		// Finer when it is zoomed in, or a small thing would jump out of the picture
		Turn.Tilt = FMath::Clamp(Turn.Tilt - Up / Turn.Zoom, 0.0, 89.0);
		Turn.Pan = FRotator::NormalizeAxis(Turn.Pan + Right / Turn.Zoom);
		Turn.Zoom = FMath::Clamp(Turn.Zoom * FMath::Pow(1.15, Closer), 1.0, 8.0);
		Seat.Sit(FSeat::Named(Views[View]), Turn, **Vehicle, Place, Seconds);
		Eye = Seat.Eye;
		Way = Seat.Way;
		if (!Seat.bOwnShown)
		{
			Player->HiddenActors.Add(Vehicle->Get());
		}
		if (FSeat::Named(Views[View]) == EView::Cockpit)
		{
			for (UStaticMeshComponent* Blade : (*Vehicle)->Solid())
			{
				Player->HiddenPrimitiveComponents.Add(Blade);
			}
		}
		if (bInside && !Cockpit)
		{
			Cockpit = GetWorld()->SpawnActor<ACockpit>();
			Cockpit->Fit(**Vehicle, true);
		}
		if (Cockpit)
		{
			Cockpit->SetActorLocationAndRotation(Eye, Seat.Cabin);
			if (Place)
			{
				Cockpit->Show(**Vehicle, Vehicles, *Place, 0);
			}
		}
		if (Player->PlayerCameraManager)
		{
			Player->PlayerCameraManager->SetFOV(Seat.Field);
		}
	}
	else if (Vehicle)
	{
		Distance = FMath::Clamp(Distance * FMath::Pow(0.85, Closer), 1.5, 800.0);
		Above = FMath::Clamp(Above - Up, -20.0, 88.0);
		// Pulled along as on a rope, so it is behind the way the vehicle goes, whichever way the vehicle points
		const FVector At = (*Vehicle)->GetActorLocation();
		FVector Behind = (Eye - At).GetSafeNormal2D();
		if (Behind.IsZero())
		{
			Behind = -(*Vehicle)->GetActorForwardVector();
		}
		Behind = Behind.RotateAngleAxis(Right, FVector::UpVector) * FMath::Cos(FMath::DegreesToRadians(Above)) + FVector::UpVector * FMath::Sin(FMath::DegreesToRadians(Above));
		Eye = At + Behind * Distance * 100;
		if (Place)
		{
			Eye.Z = FMath::Max(Eye.Z, Place->GroundAt(Eye.X, Eye.Y) + 50);
		}
		Way = (At - Eye).Rotation();
	}
	else
	{
		Way.Yaw += Right;
		Way.Pitch = FMath::Clamp(Way.Pitch + Up, -89.0, 89.0);
		const auto Held = [Player](const FKey& One, const FKey& Other) { return static_cast<double>(Player->IsInputKeyDown(One)) - static_cast<double>(Player->IsInputKeyDown(Other)); };
		const double Ground = Place ? Place->GroundAt(Eye.X, Eye.Y) : 0;
		// The higher, the faster; and along the ground, whichever way one looks
		const double Fast = FMath::Clamp(Eye.Z - Ground, 800.0, 20000.0) * (Player->IsInputKeyDown(EKeys::LeftShift) ? 3 : 1);
		const FRotator Level(0, Way.Yaw, 0);
		Eye += (Level.Vector() * Held(EKeys::W, EKeys::S) + FRotationMatrix(Level).GetUnitAxis(EAxis::Y) * Held(EKeys::D, EKeys::A) + FVector::UpVector * Held(EKeys::E, EKeys::Q)).GetClampedToMaxSize(1) * Fast * Seconds;
		Eye += Way.Vector() * Closer * 0.15 * FMath::Clamp(Eye.Z - Ground, 800.0, 20000.0);
		Eye.Z = FMath::Max(Eye.Z, (Place ? Place->GroundAt(Eye.X, Eye.Y) : 0) + 100);
	}
	SetActorLocation(Eye);
	Player->SetControlRotation(Way);
}

void AViewer::Choose(APlayerController& Player, const TMap<FString, TObjectPtr<AVehicle>>& Vehicles)
{
	FString Chosen = Follow;
	if (Player.WasInputKeyJustPressed(EKeys::F))
	{
		Chosen.Empty();
	}
	if (Player.WasInputKeyJustPressed(EKeys::Tab) && !Vehicles.IsEmpty())
	{
		TArray<FString> Ids;
		Vehicles.GetKeys(Ids);
		Ids.Sort();
		const int32 Now = Ids.Find(Follow), Step = Player.IsInputKeyDown(EKeys::LeftShift) ? Ids.Num() - 1 : 1;
		Chosen = Ids[Now == INDEX_NONE ? 0 : (Now + Step) % Ids.Num()];
	}
	FVector2D Mouse;
	if (Player.WasInputKeyJustPressed(EKeys::LeftMouseButton) && Player.GetMousePosition(Mouse.X, Mouse.Y))
	{
		// Vehicles are small from here: the nearest one to the pointer will do
		double Nearest = 45; // pixels
		for (const auto& [Id, Vehicle] : Vehicles)
		{
			FVector2D On;
			if (Player.ProjectWorldLocationToScreen(Vehicle->GetActorLocation(), On) && FVector2D::Distance(On, Mouse) < Nearest)
			{
				Nearest = FVector2D::Distance(On, Mouse);
				Chosen = Id;
			}
		}
	}
	if (Follow == Asked && !Asked.IsEmpty() && !bTaken)
	{
		for (const FKey& Key : { EKeys::W, EKeys::A, EKeys::S, EKeys::D, EKeys::E, EKeys::Q })
		{
			if (Player.WasInputKeyJustPressed(Key))
			{
				Chosen.Empty(); // to fly on alone from here
			}
		}
	}
	if (Chosen != Follow)
	{
		bTaken = true;
		Follow = Chosen;
		UE_LOG(LogHarisView, Display, TEXT("Following %s"), Follow.IsEmpty() ? TEXT("nobody") : *Follow);
	}
}

void AViewer::Stay(const FString& Id)
{
	if (Id == Asked)
	{
		return;
	}
	if (!bTaken)
	{
		Follow = Id;
	}
	else if (Id.IsEmpty())
	{
		bTaken = false; // the next one asked for is followed again
	}
	Asked = Id;
	UE_LOG(LogHarisView, Display, TEXT("HARIS asks to follow %s, following %s"), Id.IsEmpty() ? TEXT("nobody") : *Id, Follow.IsEmpty() ? TEXT("nobody") : *Follow);
}

FString AViewer::Help() const
{
	if (bHelp)
	{
		return (Follow.IsEmpty() ? FString(TEXT("W A S D move, E Q up and down, Shift faster")) : TEXT("Following ") + Follow + TEXT(", P the next view (") + Views[View] + TEXT("), F stop"))
			+ TEXT("   |   right drag to look, wheel to zoom   |   click a vehicle or Tab to follow it   |   H hide this");
	}
	return bHint && FPlatformTime::Seconds() - Began < 12 ? FString(TEXT("H for help")) : FString();
}

void AViewerHud::DrawHUD()
{
	Super::DrawHUD();
	const AViewer* Viewer = Cast<AViewer>(GetOwningPawn());
	const FString Line = Viewer ? Viewer->Help() : FString();
	if (Line.IsEmpty() || !Canvas || !GEngine)
	{
		return;
	}
	UFont* Font = GEngine->GetMediumFont();
	float Wide = 0, Tall = 0;
	GetTextSize(Line, Wide, Tall, Font);
	const float X = (Canvas->ClipX - Wide) / 2, Y = Canvas->ClipY - Tall - 18;
	DrawRect(FLinearColor(0.01f, 0.03f, 0.05f, 0.65f), X - 12, Y - 5, Wide + 24, Tall + 10);
	DrawText(Line, FLinearColor::White, X, Y, Font);
}
